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
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.TypeSubstitutor
import org.jetbrains.kotlin.types.Variance
import org.jetbrains.kotlin.types.typeUtil.supertypes

@RequiresTypeResolution
class BoundedRequestValues(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        "Unbounded collections and date ranges can make one request do too much work. Validate the item count and date span before processing the request.".withRuleGuide("AG024"),
        Debt.FIVE_MINS,
    )

    @Configuration("Simple names of annotations that bound a date span.")
    private val maxSpanAnnotationNames: Set<String> by config("MaxDateSpan") {
        it.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val resolved = expression.getResolvedCall(bindingContext) ?: return
        if (resolved.resultingDescriptor.fqNameSafe.asString() !in KTOR_RECEIVERS) return
        val type = resolved.resultingDescriptor.returnType ?: return
        inspect(type, expression)
    }

    override fun visitParameter(parameter: KtParameter) {
        super.visitParameter(parameter)
        if (parameter.ownerFunction == null) return
        if (parameter.annotationEntries.none {
                bindingContext[BindingContext.ANNOTATION, it]?.fqName?.asString() in SPRING_BINDINGS
            }) return
        val type = parameter.typeReference?.let { bindingContext[BindingContext.TYPE, it] } ?: return
        inspect(type, parameter)
    }

    private data class Property(val name: String, val type: KotlinType, val declaration: KtAnnotated)

    private fun inspect(type: KotlinType, site: PsiElement) {
        inspectType(type, site, "", 0, mutableSetOf(), RequestSpanValidation(bindingContext, site))
    }

    private fun inspectType(
        type: KotlinType,
        site: PsiElement,
        prefix: String,
        depth: Int,
        ancestors: MutableSet<ClassDescriptor>,
        validation: RequestSpanValidation,
    ) {
        if (depth >= 3) return
        val descriptor = type.constructor.declarationDescriptor as? ClassDescriptor ?: return
        if (!ancestors.add(descriptor)) return
        val declaration = DescriptorToSourceUtils.descriptorToDeclaration(descriptor) as? KtClassOrObject
        if (declaration == null) {
            ancestors.remove(descriptor)
            return
        }
        val properties = properties(declaration, TypeSubstitutor.create(type))
        for (property in properties) {
            val path = prefix + property.name
            if (property.type.isCollection()) {
                if (!property.declaration.hasSizeLimit()) {
                    finding(
                        site,
                        "$path has no recognized size limit, so one request can send more items than the service can handle. " +
                            "Set @field:Size(max = …) and enable request validation.",
                    )
                }
                val elementType = property.type.arguments.firstOrNull()?.takeUnless { it.isStarProjection }?.type
                if (elementType != null) inspectType(elementType, site, "$path[].", depth + 1, ancestors, validation)
            } else if (!property.type.isDate()) {
                inspectType(property.type, site, "$path.", depth + 1, ancestors, validation)
            }
        }
        for (start in properties.filter { it.type.isDate() }) {
            val endName = when {
                start.name == "from" -> "to"
                start.name == "start" -> "end"
                start.name.endsWith("From") -> start.name.removeSuffix("From") + "To"
                else -> null
            } ?: continue
            val end = properties.firstOrNull {
                it.name == endName && it.type.constructor == start.type.constructor
            } ?: continue
            if (start.declaration.hasSpanAnnotation() || end.declaration.hasSpanAnnotation()) continue
            if (validation.hasBound(descriptor, start.name, end.name, depth == 0)) continue
            finding(
                site,
                "$prefix${start.name}/$endName has no recognized span limit, so one request can trigger a large query. " +
                    "Reject ranges longer than the endpoint supports before running the query.",
            )
        }
        ancestors.remove(descriptor)
    }

    private fun properties(declaration: KtClassOrObject, types: TypeSubstitutor): List<Property> {
        val constructor = declaration.primaryConstructor?.valueParameters.orEmpty().filter { it.hasValOrVar() }
            .mapNotNull { property(it.name, it.typeReference, it, types) }
        val body = declaration.declarations.filterIsInstance<KtProperty>()
            .mapNotNull { property(it.name, it.typeReference, it, types) }
        return constructor + body
    }

    private fun property(
        name: String?,
        reference: KtTypeReference?,
        declaration: KtDeclaration,
        types: TypeSubstitutor,
    ): Property? {
        if (declaration.hasModifier(KtTokens.PRIVATE_KEYWORD) || declaration.hasModifier(KtTokens.PROTECTED_KEYWORD) ||
            declaration.hasModifier(KtTokens.INTERNAL_KEYWORD)) return null
        val type = reference?.let { bindingContext[BindingContext.TYPE, it] }
            ?: (bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, declaration] as? VariableDescriptor)?.type
            ?: return null
        return Property(name ?: return null, types.safeSubstitute(type, Variance.INVARIANT), declaration)
    }

    private fun KotlinType.isCollection(): Boolean = (listOf(this) + supertypes()).any {
        val name = it.constructor.declarationDescriptor?.fqNameSafe?.asString()
        name in COLLECTIONS || name in ARRAYS
    }

    private fun KotlinType.isDate(): Boolean = constructor.declarationDescriptor?.fqNameSafe?.asString() in DATES

    private fun KtAnnotated.hasSpanAnnotation() = annotationEntries.any {
        it.shortName?.asString() in maxSpanAnnotationNames
    }

    private fun KtAnnotated.hasSizeLimit(): Boolean = annotationEntries.any { entry ->
        val annotation = bindingContext[BindingContext.ANNOTATION, entry] ?: return@any false
        if (annotation.fqName?.asString() !in SIZE_ANNOTATIONS) return@any false
        when (entry.useSiteTarget?.getAnnotationUseSiteTarget()) {
            AnnotationUseSiteTarget.FIELD, AnnotationUseSiteTarget.PROPERTY_GETTER -> Unit
            null -> if (this is KtParameter) return@any false
            else -> return@any false
        }
        val max = annotation.allValueArguments.entries.firstOrNull { it.key.asString() == "max" }?.value?.value as? Int
        max != null && max >= 0 && max < Int.MAX_VALUE
    }

    private fun finding(site: PsiElement, message: String) {
        report(CodeSmell(issue, Entity.from(site), message.withRuleGuide("AG024")))
    }

    private companion object {
        val KTOR_RECEIVERS = setOf("io.ktor.server.request.receive", "io.ktor.server.request.receiveNullable")
        val SPRING_BINDINGS = setOf("org.springframework.web.bind.annotation.RequestBody", "org.springframework.web.bind.annotation.ModelAttribute")
        val SIZE_ANNOTATIONS = setOf("jakarta.validation.constraints.Size", "javax.validation.constraints.Size")
        val COLLECTIONS = setOf("Collection", "List", "Set").flatMap {
            listOf("kotlin.collections.$it", "kotlin.collections.Mutable$it", "java.util.$it")
        }.toSet()
        val ARRAYS = setOf("Array", "ByteArray", "ShortArray", "IntArray", "LongArray", "FloatArray",
            "DoubleArray", "BooleanArray", "CharArray").mapTo(mutableSetOf()) { "kotlin.$it" }
        val DATES = setOf("java.time.LocalDate", "java.time.LocalDateTime", "java.time.Instant", "java.time.OffsetDateTime")
    }
}
