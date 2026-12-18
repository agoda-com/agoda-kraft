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
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtBreakExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtContinueExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val HEADER_WARNING = "The client can set this header, so it does not prove who sent the request. Use the authenticated caller's identity for this decision."

@RequiresTypeResolution
class SpoofableRequestHeaders(config: Config) : Rule(config) {
    override val issue = Issue(javaClass.simpleName, Severity.Defect, HEADER_WARNING.withRuleGuide("AG023"), Debt.FIVE_MINS)

    @Configuration("Header names compared case-insensitively.")
    private val headerNames: Set<String> by config("x-forwarded-for,x-forwarded-host,x-real-ip,host") {
        csv(it).mapTo(mutableSetOf()) { name -> name.lowercase() }
    }

    @Configuration("Prefixes of decision function names.")
    private val decisionFunctionNames: List<String> by config("isInternal,isTrusted,shouldSkip", ::csv)

    @Configuration("Resolved helper names whose results are trusted.")
    private val trustedHeaderHelpers: Set<String> by config("") { csv(it).toSet() }

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        if (decisionFunctionNames.none { function.name?.startsWith(it) == true }) return
        val body = function.bodyExpression ?: return
        val aliases = mutableMapOf<DeclarationDescriptor, KtExpression>()
        body.collectDescendantsOfType<KtProperty>().filter { it.isLocal && !it.isVar && it.belongsTo(function) }
            .forEach { property ->
                val descriptor = bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, property]
                val initializer = property.initializer
                if (descriptor != null && initializer != null) aliases[descriptor] = initializer
            }
        val annotated = mutableMapOf<DeclarationDescriptor, PsiElement>()
        function.valueParameters.forEach { parameter ->
            val descriptor = bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, parameter] ?: return@forEach
            for (annotation in parameter.annotationEntries) {
                val resolved = bindingContext[BindingContext.ANNOTATION, annotation] ?: continue
                if (resolved.fqName?.asString() != "org.springframework.web.bind.annotation.RequestHeader") continue
                val attributes = resolved.allValueArguments
                val name = (attributes[Name.identifier("name")]?.value as? String)?.takeIf(String::isNotEmpty)
                    ?: (attributes[Name.identifier("value")]?.value as? String)?.takeIf(String::isNotEmpty)
                    ?: parameter.name
                if (name != null && isHeader(name)) annotated[descriptor] = annotation
            }
        }
        val decisions = mutableListOf<KtExpression>()
        fun addValue(expression: KtExpression) {
            when (expression) {
                is KtBlockExpression -> expression.statements.lastOrNull()?.let(::addValue)
                is KtIfExpression -> {
                    expression.condition?.let(decisions::add)
                    expression.then?.let(::addValue)
                    expression.`else`?.let(::addValue)
                }
                is KtWhenExpression -> {
                    expression.subjectExpression?.let(decisions::add)
                    expression.entries.forEach { entry ->
                        entry.conditions.forEach { condition ->
                            condition.collectDescendantsOfType<KtExpression>().forEach(decisions::add)
                        }
                        entry.expression?.let(::addValue)
                    }
                }
                else -> decisions += expression
            }
        }
        val returnType = bindingContext[BindingContext.FUNCTION, function]?.returnType
        if (returnType?.constructor?.declarationDescriptor?.fqNameSafe?.asString() != "kotlin.Unit") {
            if (!function.hasBlockBody()) addValue(body)
            body.collectDescendantsOfType<KtReturnExpression>().filter { it.exits(function) }
                .mapNotNull { it.returnedExpression }.forEach(::addValue)
        }
        body.collectDescendantsOfType<KtIfExpression>().filter { it.belongsTo(function) && it.controlsExit(function) }
            .mapNotNullTo(decisions) { it.condition }
        body.collectDescendantsOfType<KtWhenExpression>().filter { it.belongsTo(function) && it.controlsExit(function) }
            .forEach { expression ->
                expression.subjectExpression?.let(decisions::add)
                expression.entries.flatMap { it.conditions.toList() }.forEach { condition ->
                    condition.collectDescendantsOfType<KtExpression>().forEach(decisions::add)
                }
            }
        val findings = linkedSetOf<PsiElement>()
        val visitedAliases = mutableSetOf<DeclarationDescriptor>()
        fun trace(element: PsiElement) {
            if (element is KtNamedFunction && element !== function) return
            val call = element as? KtCallExpression ?: (element as? KtQualifiedExpression)?.selectorExpression as? KtCallExpression
            if (call != null && call.isTrustedHelper()) return
            if (element is KtNameReferenceExpression) {
                val descriptor = bindingContext[BindingContext.REFERENCE_TARGET, element]
                annotated[descriptor]?.let(findings::add)
                if (descriptor != null && visitedAliases.add(descriptor)) aliases[descriptor]?.let(::trace)
            }
            if (element is KtCallExpression && element.isHeaderCall()) findings += element
            if (element is KtArrayAccessExpression && element.isHeaderAccess()) findings += element
            element.children.forEach(::trace)
        }
        decisions.forEach(::trace)
        findings.forEach { report(CodeSmell(issue, Entity.from(it), HEADER_WARNING.withRuleGuide("AG023"))) }
    }

    private fun PsiElement.belongsTo(function: KtNamedFunction) = getStrictParentOfType<KtNamedFunction>() == function

    private fun KtReturnExpression.exits(function: KtNamedFunction): Boolean {
        val label = getTargetLabel() ?: return belongsTo(function)
        return bindingContext[BindingContext.LABEL_TARGET, label] == function
    }

    private fun PsiElement.controlsExit(function: KtNamedFunction): Boolean = collectDescendantsOfType<KtExpression>().any {
        when (it) {
            is KtReturnExpression -> it.exits(function)
            is KtBreakExpression, is KtContinueExpression -> it.belongsTo(function)
            else -> false
        }
    }

    private fun KtCallExpression.isTrustedHelper(): Boolean {
        if (trustedHeaderHelpers.isEmpty()) return false
        val descriptor = getResolvedCall(bindingContext)?.resultingDescriptor ?: return false
        return descriptor.name.asString() in trustedHeaderHelpers || descriptor.fqNameSafe.asString() in trustedHeaderHelpers
    }

    private fun KtCallExpression.isHeaderCall(): Boolean {
        val resolved = getResolvedCall(bindingContext) ?: return false
        val name = resolved.resultingDescriptor.name.asString()
        val qualified = parent as? KtQualifiedExpression ?: return false
        if (qualified.selectorExpression != this) return false
        val receiver = qualified.receiverExpression
        val matchesApi = (name == "getHeader" && receiver.isType(SERVLET_REQUESTS)) ||
            (name == "get" && receiver.isType(KTOR_HEADERS))
        return matchesApi && valueArguments.firstOrNull()?.getArgumentExpression()?.constantString()?.let(::isHeader) == true
    }

    private fun KtArrayAccessExpression.isHeaderAccess(): Boolean =
        arrayExpression?.isType(KTOR_HEADERS) == true && getResolvedCall(bindingContext) != null &&
            indexExpressions.firstOrNull()?.constantString()?.let(::isHeader) == true

    private fun KtExpression.isType(names: Set<String>): Boolean {
        val type = bindingContext.getType(this)?.makeNotNullable() ?: return false
        return (listOf(type) + type.supertypes()).any {
            it.constructor.declarationDescriptor?.fqNameSafe?.asString() in names
        }
    }

    private fun KtExpression.constantString(): String? {
        val type = bindingContext.getType(this)
        if (type != null) {
            val constant = bindingContext[BindingContext.COMPILE_TIME_VALUE, this]
            val value = constant?.getValue(type)
            if (value is String) return value
        }
        val descriptor = (this as? KtNameReferenceExpression)?.let { bindingContext[BindingContext.REFERENCE_TARGET, it] }
        return (descriptor as? VariableDescriptor)?.compileTimeInitializer?.value as? String
    }

    private fun isHeader(name: String) = name.lowercase() in headerNames

    private companion object {
        fun csv(value: String): List<String> = value.split(',').map(String::trim).filter(String::isNotEmpty)

        val KTOR_HEADERS = setOf("io.ktor.http.Headers")
        val SERVLET_REQUESTS = setOf("jakarta.servlet.http.HttpServletRequest", "javax.servlet.http.HttpServletRequest")
    }
}
