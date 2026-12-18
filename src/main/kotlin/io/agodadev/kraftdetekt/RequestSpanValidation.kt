package io.agodadev.kraftdetekt

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrefixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.constants.ArrayValue
import org.jetbrains.kotlin.resolve.constants.KClassValue
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.resolve.descriptorUtil.module
import org.jetbrains.kotlin.types.typeUtil.supertypes

internal class RequestSpanValidation(private val bindingContext: BindingContext, private val site: PsiElement) {
    private data class Span(val type: ClassDescriptor, val start: String, val end: String)
    private data class RequestValue(val declaration: DeclarationDescriptor, val scope: KtExpression)
    private data class Call(val expression: KtCallExpression, val receiver: KtExpression?)

    private val request by lazy(LazyThreadSafetyMode.NONE) {
        when (site) {
            is KtParameter -> site.ownerFunction?.bodyExpression?.let { scope ->
                bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, site]?.let { RequestValue(it, scope) }
            }
            is KtCallExpression -> {
                val expression = (site.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == site } ?: site
                val property = expression.parent as? KtProperty
                if (property == null || property.initializer != expression || property.isVar) null else {
                    val scope = property.parent as? KtBlockExpression
                    val descriptor = bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, property]
                    if (scope != null && descriptor != null) RequestValue(descriptor, scope) else null
                }
            }
            else -> null
        }
    }

    private val springValidators by lazy(LazyThreadSafetyMode.NONE) {
        val controller = site.getStrictParentOfType<KtClassOrObject>()
        controller?.declarations.orEmpty().filterIsInstance<KtNamedFunction>()
            .filter { function -> function.annotationEntries.any { bindingContext[BindingContext.ANNOTATION, it]?.fqName?.asString() == INIT_BINDER } }
            .flatMap { function -> function.bodyExpression.statements() }
            .mapNotNull { it.asCall() }
            .filter { call -> call.name() in BINDER_METHODS }
            .flatMap { call -> call.expression.valueArguments }
            .mapNotNull { argument -> bindingContext.getType(argument.getArgumentExpression() ?: return@mapNotNull null)
                ?.constructor?.declarationDescriptor as? ClassDescriptor }
            .distinct()
    }

    fun hasBound(type: ClassDescriptor, start: String, end: String, atRoot: Boolean): Boolean {
        val span = Span(type, start, end)
        if (type.constraintValidators().any { validator ->
                validator.functions("isValid").any { function ->
                    val parameter = function.valueParameters.firstOrNull()?.descriptor() ?: return@any false
                    parameter.typeIs(type) && function.proves(span, parameter, true)
                }
            }) return true
        if (!atRoot) return false
        if (springValidators.any { validator ->
                validator.defaultType.supertypes().any { it.constructor.declarationDescriptor?.fqNameSafe?.asString() == SPRING_VALIDATOR } &&
                    validator.functions("validate").any { function ->
                        val parameter = function.valueParameters.firstOrNull()?.descriptor() ?: return@any false
                        function.bodyExpression.statements().any { it.guards(span, parameter, allowSpringRejection = true) }
                    }
            }) return true
        val value = request ?: return false
        return value.scope.statements().any { statement ->
            if (statement.guards(span, value.declaration)) return@any true
            val call = statement.asCall() ?: return@any false
            if (call.name() in GUARDS) {
                return@any call.argument(0)?.asCall()?.validatedByHelper(span, value.declaration, true) == true
            }
            call.validatedByHelper(span, value.declaration, false)
        }
    }

    private fun Call.validatedByHelper(span: Span, request: DeclarationDescriptor, predicate: Boolean): Boolean {
        val resolved = expression.getResolvedCall(bindingContext) ?: return false
        val function = DescriptorToSourceUtils.descriptorToDeclaration(resolved.resultingDescriptor.original) as? KtNamedFunction
            ?: return false
        val index = resolved.valueArgumentsByIndex.orEmpty().indexOfFirst { value ->
            value.arguments.singleOrNull()?.getArgumentExpression()?.refersTo(request) == true
        }
        val parameter = function.valueParameters.getOrNull(index)?.descriptor() ?: return false
        return parameter.typeIs(span.type) && function.proves(span, parameter, predicate)
    }

    private fun KtNamedFunction.proves(span: Span, parameter: DeclarationDescriptor, predicate: Boolean): Boolean {
        val body = bodyExpression ?: return false
        if (predicate) {
            val result = if (body is KtBlockExpression) {
                if (body.statements.size != 1) return false
                (body.statements.single() as? KtReturnExpression)?.returnedExpression ?: return false
            } else body
            return result.comparesSpan(span, parameter, rejectsExcess = false)
        }
        return body.statements().any { it.guards(span, parameter) }
    }

    private fun KtExpression.guards(span: Span, parameter: DeclarationDescriptor, allowSpringRejection: Boolean = false): Boolean {
        val call = asCall()
        if (call?.name() in GUARDS) {
            return call?.argument(0)?.comparesSpan(span, parameter, rejectsExcess = false) == true
        }
        val branch = this as? KtIfExpression ?: return false
        val rejection = branch.then.statements().firstOrNull() ?: return false
        if (rejection !is KtThrowExpression && !(allowSpringRejection && rejection.asCall()?.name() in REJECTIONS)) return false
        return branch.condition?.comparesSpan(span, parameter, rejectsExcess = true) == true
    }

    private fun KtExpression.comparesSpan(span: Span, parameter: DeclarationDescriptor, rejectsExcess: Boolean): Boolean {
        val expression = KtPsiUtil.deparenthesize(this)
        if (expression is KtPrefixExpression && expression.operationToken == KtTokens.EXCL) {
            return expression.baseExpression?.comparesSpan(span, parameter, !rejectsExcess) == true
        }
        val comparison = expression as? KtBinaryExpression ?: return false
        val left = comparison.left ?: return false
        val right = comparison.right ?: return false
        if (comparison.operationToken == KtTokens.ANDAND && !rejectsExcess ||
            comparison.operationToken == KtTokens.OROR && rejectsExcess) {
            return left.comparesSpan(span, parameter, rejectsExcess) || right.comparesSpan(span, parameter, rejectsExcess)
        }
        val upperBoundOnRight = when (comparison.operationToken) {
            KtTokens.LT, KtTokens.LTEQ -> !rejectsExcess
            KtTokens.GT, KtTokens.GTEQ -> rejectsExcess
            else -> return false
        }
        val (difference, limit) = if (upperBoundOnRight) left to right else right to left
        return difference.measures(span, parameter) && limit.isFiniteLimit()
    }

    private fun KtExpression.measures(span: Span, parameter: DeclarationDescriptor): Boolean {
        val call = asCall()
        val name = call?.name()
        if (name in INTERVAL_METHODS) {
            return call?.argument(0)?.isEndpoint(span, span.start, parameter) == true &&
                call.argument(1)?.isEndpoint(span, span.end, parameter) == true
        }
        if (name in DURATION_CONVERSIONS) return call?.receiver?.measures(span, parameter) == true
        if (name in UNTIL_METHODS) {
            return call?.receiver?.isEndpoint(span, span.start, parameter) == true &&
                call.argument(0)?.isEndpoint(span, span.end, parameter) == true
        }
        val difference = KtPsiUtil.deparenthesize(this) as? KtBinaryExpression ?: return false
        if (difference.operationToken != KtTokens.MINUS) return false
        val end = difference.left?.asCall() ?: return false
        val start = difference.right?.asCall() ?: return false
        return end.name() in DATE_CONVERSIONS && end.name() == start.name() &&
            end.receiver?.isEndpoint(span, span.end, parameter) == true &&
            start.receiver?.isEndpoint(span, span.start, parameter) == true
    }

    private fun KtExpression.isEndpoint(span: Span, name: String, parameter: DeclarationDescriptor): Boolean {
        val qualified = KtPsiUtil.deparenthesize(this) as? KtQualifiedExpression ?: return false
        val reference = qualified.selectorExpression as? KtNameReferenceExpression ?: return false
        val property = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? PropertyDescriptor ?: return false
        return property.containingDeclaration == span.type && property.name.asString() == name &&
            qualified.receiverExpression.refersTo(parameter)
    }

    private fun KtExpression.refersTo(target: DeclarationDescriptor): Boolean {
        val expression = KtPsiUtil.deparenthesize(this)
        if (expression is KtBinaryExpressionWithTypeRHS) return expression.left.refersTo(target)
        if (expression is KtBinaryExpression && expression.operationToken == KtTokens.ELVIS &&
            (expression.right is KtReturnExpression || expression.right is KtThrowExpression)) {
            return expression.left?.refersTo(target) == true
        }
        val reference = expression as? KtNameReferenceExpression ?: return false
        val descriptor = bindingContext[BindingContext.REFERENCE_TARGET, reference] ?: return false
        if (descriptor == target) return true
        val alias = DescriptorToSourceUtils.descriptorToDeclaration(descriptor) as? KtProperty ?: return false
        return alias.isLocal && !alias.isVar && alias.textOffset >= target.sourceOffset() && alias.textOffset < reference.textOffset &&
            alias.initializer?.refersTo(target) == true
    }

    private fun DeclarationDescriptor.sourceOffset(): Int = DescriptorToSourceUtils.descriptorToDeclaration(this)?.textOffset ?: 0

    private fun KtExpression.isFiniteLimit(): Boolean {
        val expression = KtPsiUtil.deparenthesize(this) ?: return false
        val type = bindingContext.getType(expression) ?: return false
        val value = bindingContext[BindingContext.COMPILE_TIME_VALUE, expression]?.getValue(type)
        if (value is Number) return value.toLong() in 0 until Long.MAX_VALUE && value != Int.MAX_VALUE
        val call = expression.asCall() ?: return false
        return call.name() in DURATION_LIMITS && call.argument(0)?.isFiniteLimit() == true
    }

    private fun ClassDescriptor.constraintValidators(): Sequence<ClassDescriptor> = annotations.asSequence().flatMap { annotation ->
        val annotationType = annotation.type.constructor.declarationDescriptor as? ClassDescriptor ?: return@flatMap emptySequence()
        annotationType.annotations.asSequence().filter { it.fqName?.asString() in CONSTRAINTS }
            .flatMap { (it.allValueArguments[Name.identifier("validatedBy")] as? ArrayValue)?.value.orEmpty().asSequence() }
            .filterIsInstance<KClassValue>()
            .mapNotNull { it.getArgumentType(module).constructor.declarationDescriptor as? ClassDescriptor }
    }

    private fun ClassDescriptor.functions(name: String): Sequence<KtNamedFunction> =
        (DescriptorToSourceUtils.descriptorToDeclaration(this) as? KtClassOrObject)?.declarations.orEmpty()
            .asSequence().filterIsInstance<KtNamedFunction>().filter { it.name == name }

    private fun KtParameter.descriptor(): DeclarationDescriptor? = bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, this]

    private fun DeclarationDescriptor.typeIs(type: ClassDescriptor): Boolean =
        (this as? VariableDescriptor)?.type?.constructor?.declarationDescriptor == type

    private fun KtExpression?.statements(): List<KtExpression> = when (this) {
        null -> emptyList()
        is KtBlockExpression -> statements
        else -> listOf(this)
    }

    private fun KtExpression.asCall(): Call? = when (val expression = KtPsiUtil.deparenthesize(this)) {
        is KtQualifiedExpression -> (expression.selectorExpression as? KtCallExpression)?.let { Call(it, expression.receiverExpression) }
        is KtCallExpression -> Call(expression, null)
        else -> null
    }

    private fun Call.name(): String? = expression.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()

    private fun Call.argument(index: Int): KtExpression? = expression.getResolvedCall(bindingContext)?.valueArgumentsByIndex
        ?.getOrNull(index)?.arguments?.singleOrNull()?.getArgumentExpression()

    private companion object {
        const val INIT_BINDER = "org.springframework.web.bind.annotation.InitBinder"
        const val SPRING_VALIDATOR = "org.springframework.validation.Validator"
        val GUARDS = setOf("kotlin.require", "kotlin.check")
        val CONSTRAINTS = setOf("jakarta.validation.Constraint", "javax.validation.Constraint")
        val BINDER_METHODS = setOf("org.springframework.validation.DataBinder", "org.springframework.web.bind.WebDataBinder")
            .flatMap { owner -> listOf("setValidator", "addValidators", "replaceValidators").map { "$owner.$it" } }.toSet()
        val REJECTIONS = setOf("org.springframework.validation.Errors.reject", "org.springframework.validation.Errors.rejectValue")
        val INTERVAL_METHODS = setOf("java.time.temporal.ChronoUnit.between", "java.time.Duration.between")
        val UNTIL_METHODS = setOf("LocalDate", "LocalDateTime", "Instant", "OffsetDateTime").mapTo(mutableSetOf()) { "java.time.$it.until" }
        val DURATION_CONVERSIONS = setOf("toDays", "toHours", "toMinutes", "toSeconds", "toMillis", "toNanos")
            .mapTo(mutableSetOf()) { "java.time.Duration.$it" }
        val DATE_CONVERSIONS = setOf("java.time.LocalDate.toEpochDay", "java.time.Instant.toEpochMilli", "java.time.Instant.getEpochSecond")
        val DURATION_LIMITS = setOf("ofDays", "ofHours", "ofMinutes", "ofSeconds", "ofMillis", "ofNanos")
            .mapTo(mutableSetOf()) { "java.time.Duration.$it" }
    }
}
