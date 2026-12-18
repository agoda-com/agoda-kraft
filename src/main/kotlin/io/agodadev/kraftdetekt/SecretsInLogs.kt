package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.config
import io.gitlab.arturbosch.detekt.api.internal.Configuration
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType

private const val SECRET_LOG_MESSAGE = "Logs can retain credentials and private request data. Replace this value with a non-sensitive field, such as a request ID."

@RequiresTypeResolution
class SecretsInLogs(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        SECRET_LOG_MESSAGE.withRuleGuide("AG021"),
        Debt.FIVE_MINS,
    )

    @Configuration("Sensitive symbol names, separated by commas.")
    private val sensitiveNameParts: Set<String> by config("token,password,secret,apikey,connectionstring,cookie,authorization") {
        csv(it).mapTo(mutableSetOf()) { name -> name.lowercase() }
    }

    @Configuration("Methods that produce safe projections, separated by commas.")
    private val safeProjectionMethods: Set<String> by config("") { csv(it).toSet() }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val resolved = expression.getResolvedCall(bindingContext) ?: return
        val descriptor = resolved.resultingDescriptor
        val name = descriptor.name.asString()
        val owner = descriptor.containingDeclaration.fqNameSafe.asString()
        val leaks = when {
            name in LEVELS && owner in LOGGERS ->
                expression.valueArguments.any { it.getArgumentExpression()?.let(::exposesPrivateData) == true }
            owner == "org.slf4j.MDC" && name in MDC_WRITERS ->
                resolved.valueArgumentsByIndex.orEmpty().any { value ->
                    value.arguments.any { it.getArgumentExpression()?.let(::exposesPrivateData) == true }
                }
            owner == "mu" && name == "withLoggingContext" ->
                resolved.valueArgumentsByIndex?.firstOrNull()?.arguments.orEmpty()
                    .any { it.getArgumentExpression()?.let(::exposesPrivateData) == true }
            else -> false
        }
        if (leaks) report(CodeSmell(issue, Entity.from(expression), SECRET_LOG_MESSAGE.withRuleGuide("AG021")))
    }

    private fun exposesPrivateData(expression: KtExpression): Boolean = exposesPrivateData(expression, mutableSetOf())

    private fun exposesPrivateData(expression: KtExpression, visited: MutableSet<DeclarationDescriptor>): Boolean {
        val value = KtPsiUtil.deparenthesize(expression) ?: return false
        val call = (value as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression ?: value as? KtCallExpression
        if (call != null && call.isSafeProjection()) return false
        if (isHttpObject(bindingContext.getType(value))) return true
        return when (value) {
            is KtNameReferenceExpression -> sensitiveReference(value, visited)
            is KtQualifiedExpression -> {
                val selector = value.selectorExpression ?: return false
                val method = (selector as? KtCallExpression)?.calleeExpression?.text
                isHttpCollection(value) || exposesPrivateData(selector, visited) ||
                    (method in VALUE_FORMATTERS && exposesPrivateData(value.receiverExpression, visited))
            }
            is KtCallExpression -> {
                val fqName = value.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()
                fqName in BODY_READERS ||
                    value.valueArguments.any { it.getArgumentExpression()?.let { arg -> exposesPrivateData(arg, visited) } == true }
            }
            is KtStringTemplateExpression -> value.entries.filterIsInstance<KtStringTemplateEntryWithExpression>()
                .any { it.expression?.let { part -> exposesPrivateData(part, visited) } == true }
            is KtBinaryExpression -> value.left?.let { exposesPrivateData(it, visited) } == true ||
                value.right?.let { exposesPrivateData(it, visited) } == true
            is KtIfExpression -> value.then?.let { exposesPrivateData(it, visited) } == true ||
                value.`else`?.let { exposesPrivateData(it, visited) } == true
            is KtWhenExpression -> value.entries.any { it.expression?.let { part -> exposesPrivateData(part, visited) } == true }
            is KtLambdaExpression -> value.bodyExpression?.statements?.lastOrNull()
                ?.let { exposesPrivateData(it, visited) } == true
            is KtBlockExpression -> value.statements.lastOrNull()?.let { exposesPrivateData(it, visited) } == true
            is KtReturnExpression -> value.returnedExpression?.let { exposesPrivateData(it, visited) } == true
            else -> false
        }
    }

    private fun sensitiveReference(reference: KtNameReferenceExpression, visited: MutableSet<DeclarationDescriptor>): Boolean {
        val descriptor = bindingContext[BindingContext.REFERENCE_TARGET, reference] ?: return false
        if (descriptor.annotations.hasAnnotation(REQUEST_BODY)) return true
        if (descriptor.name.asString().lowercase() in sensitiveNameParts) return true
        if (!visited.add(descriptor)) return false
        val declaration = DescriptorToSourceUtils.descriptorToDeclaration(descriptor) as? KtProperty ?: return false
        return !declaration.isVar && declaration.initializer?.let { exposesPrivateData(it, visited) } == true
    }

    private fun KtCallExpression.isSafeProjection(): Boolean {
        if (safeProjectionMethods.isEmpty()) return false
        val descriptor = getResolvedCall(bindingContext)?.resultingDescriptor ?: return false
        return descriptor.name.asString() in safeProjectionMethods || descriptor.fqNameSafe.asString() in safeProjectionMethods
    }

    private fun isHttpCollection(expression: KtQualifiedExpression): Boolean {
        val receiverType = bindingContext.getType(expression.receiverExpression)
        if (!isHttpObject(receiverType)) return false
        val selector = expression.selectorExpression ?: return false
        val name = when (selector) {
            is KtNameReferenceExpression -> selector.getReferencedName()
            is KtCallExpression -> {
                if (selector.valueArguments.isNotEmpty()) return false
                selector.getResolvedCall(bindingContext)?.resultingDescriptor?.name?.asString()
            }
            else -> null
        }
        return name in HTTP_COLLECTIONS
    }

    private fun isHttpObject(type: KotlinType?, visited: MutableSet<String> = mutableSetOf()): Boolean {
        val constructor = type?.constructor ?: return false
        val name = constructor.declarationDescriptor?.fqNameSafe?.asString() ?: return false
        if (name in HTTP_OBJECTS) return true
        if (!visited.add(name)) return false
        return constructor.supertypes.any { isHttpObject(it, visited) }
    }

    private companion object {
        fun csv(value: String): List<String> = value.split(',').map(String::trim).filter(String::isNotEmpty)

        val LEVELS = setOf("trace", "debug", "info", "warn", "error")
        val LOGGERS = setOf("org.slf4j.Logger", "mu.KLogger")
        val MDC_WRITERS = setOf("put", "putCloseable", "setContextMap")
        val REQUEST_BODY = FqName("org.springframework.web.bind.annotation.RequestBody")
        val BODY_READERS = setOf("receive", "receiveNullable", "receiveText", "receiveChannel")
            .mapTo(mutableSetOf()) { "io.ktor.server.request.$it" }
        val VALUE_FORMATTERS = setOf("toString", "format", "formatted")
        val HTTP_OBJECTS = setOf(
            "io.ktor.server.request.ApplicationRequest", "io.ktor.server.response.ApplicationResponse",
            "jakarta.servlet.ServletRequest", "jakarta.servlet.ServletResponse",
            "javax.servlet.ServletRequest", "javax.servlet.ServletResponse",
            "org.springframework.http.HttpRequest", "org.springframework.http.HttpResponse",
            "org.springframework.http.HttpEntity",
            "org.springframework.http.server.ServerHttpRequest", "org.springframework.http.server.ServerHttpResponse",
        )
        val HTTP_COLLECTIONS = setOf(
            "headers", "headerNames", "cookies", "queryParameters", "parameters", "parameterMap",
            "parameterNames", "body", "inputStream", "reader",
            "getHeaderNames", "getCookies", "getParameterMap", "getParameterNames",
            "getInputStream", "getReader", "getBody",
        )
    }
}
