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
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val NULLABLE_COLLECTION_TYPE = "%s is a nullable %s, so callers may have to handle both null and empty. Use a non-null collection and represent no elements with an empty value unless 'not provided' and 'empty' mean different things."

@RequiresTypeResolution
class NullableCollectionType(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG014: This rule detects nullable standard collection types in signatures and property declarations. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG014.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Annotation names (simple or fully qualified) that exempt a declaration from this rule.")
    private val allowedAnnotations: List<String> by config(emptyList<String>())

    @Configuration("Check function parameter types.")
    private val checkParameters: Boolean by config(true)

    @Configuration("Check function return types.")
    private val checkReturnTypes: Boolean by config(true)

    @Configuration("Check property types, including properties declared in a primary constructor.")
    private val checkProperties: Boolean by config(true)

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        if (function.hasModifier(KtTokens.OVERRIDE_KEYWORD) || function.isAllowed()) return
        if (checkReturnTypes) {
            function.typeReference?.let { check(it, "Return type of '${function.name}'") }
        }
        if (checkParameters && function.name != "main") {
            function.valueParameters
                .filterNot { it.isAllowed() }
                .forEach { parameter -> parameter.typeReference?.let { check(it, "Parameter '${parameter.name}'") } }
        }
    }

    override fun visitProperty(property: KtProperty) {
        super.visitProperty(property)
        if (!checkProperties || property.isLocal) return
        if (property.hasModifier(KtTokens.OVERRIDE_KEYWORD) || property.isAllowed()) return
        property.typeReference?.let { check(it, "Property '${property.name}'") }
    }

    override fun visitParameter(parameter: KtParameter) {
        super.visitParameter(parameter)
        if (!checkProperties || !parameter.hasValOrVar()) return
        if (parameter.hasModifier(KtTokens.OVERRIDE_KEYWORD) || parameter.isAllowed()) return
        parameter.typeReference?.let { check(it, "Property '${parameter.name}'") }
    }

    private fun check(typeReference: KtTypeReference, subject: String) {
        val type = bindingContext[BindingContext.TYPE, typeReference] ?: return
        if (!type.isMarkedNullable) return
        val name = type.constructor.declarationDescriptor?.fqNameSafe?.asString() ?: return
        if (name !in STANDARD_COLLECTIONS) return
        val message = NULLABLE_COLLECTION_TYPE.format(subject, name.substringAfterLast('.'))
        report(CodeSmell(issue, Entity.from(typeReference), message.withRuleGuide("AG014")))
    }

    private fun KtAnnotated.isAllowed(): Boolean {
        if (allowedAnnotations.isEmpty()) return false
        return annotationEntries.any { entry ->
            val shortName = entry.shortName?.asString()
            val qualified = bindingContext[BindingContext.ANNOTATION, entry]?.fqName?.asString()
            allowedAnnotations.any { it == shortName || it == qualified }
        }
    }

    private companion object {
        val STANDARD_COLLECTIONS = setOf("List", "Set", "Map", "Collection", "Iterable")
            .flatMap { listOf("kotlin.collections.$it", "kotlin.collections.Mutable$it") }
            .toSet()
    }
}
