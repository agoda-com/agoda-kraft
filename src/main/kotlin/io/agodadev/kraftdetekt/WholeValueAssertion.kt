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
import org.jetbrains.kotlin.descriptors.CallableMemberDescriptor
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.incremental.components.NoLookupLocation
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val SEPARATE_FIELD_ASSERTIONS = "This test checks %s properties of '%s' separately, so a failure shows only the first mismatch. Compare it with an expected object using assertEquals to see both whole values."

@RequiresTypeResolution
class WholeValueAssertion(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG010: This rule detects several property assertions on the same data class value after an assertNotNull check. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG010.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Number of distinct field assertions on one value that triggers the rule.")
    private val minFieldAssertions: Int by config(2)

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        val statements = function.bodyBlockExpression?.statements ?: return
        val reportedTargets = mutableSetOf<DeclarationDescriptor>()
        statements.forEachIndexed { index, statement ->
            val checked = statement.checkedValue() ?: return@forEachIndexed
            if (checked in reportedTargets || !checked.isCandidate()) return@forEachIndexed

            val fieldAssertions = statements.asSequence().drop(index + 1)
                .map { it.fieldAssertion(checked) }
                .takeWhile { it != null }
                .filterNotNull()
                .toList()
            if (fieldAssertions.distinctBy { it.first }.size < minFieldAssertions.coerceAtLeast(1)) return@forEachIndexed

            reportedTargets += checked
            val first = fieldAssertions.first().second
            val fieldCount = fieldAssertions.distinctBy { it.first }.size
            val message = SEPARATE_FIELD_ASSERTIONS.format(fieldCount, checked.name)
            report(CodeSmell(issue, Entity.from(first), message.withRuleGuide("AG010")))
        }
    }

    /** The variable proven non-null by `assertNotNull(x)` or `val x = assertNotNull(call())`. */
    private fun KtExpression.checkedValue(): VariableDescriptor? {
        if (this is KtProperty) {
            val call = initializer?.asCall() ?: return null
            if (call.assertionName() != "assertNotNull") return null
            return bindingContext[BindingContext.VARIABLE, this]
        }
        val call = asCall() ?: return null
        if (call.assertionName() != "assertNotNull") return null
        val argument = call.valueArguments.firstOrNull()?.takeIf { !it.isNamed() }?.getArgumentExpression()
        val reference = argument as? KtNameReferenceExpression ?: return null
        return bindingContext[BindingContext.REFERENCE_TARGET, reference] as? VariableDescriptor
    }

    private fun VariableDescriptor.isCandidate(): Boolean {
        if (isVar) return false
        if (this is PropertyDescriptor && isConst) return false
        val type = type
        val declaration = type.constructor.declarationDescriptor as? ClassDescriptor ?: return false
        val typeName = declaration.fqNameSafe.asString()
        if (typeName.startsWith("kotlin.") || typeName.startsWith("java.")) return false
        // Whole-value equality only exists for data classes; a plain class compares by identity, so comparing it
        // with a separately built expected object would fail.
        return declaration.isData && declaration.hasGeneratedEquals() && type.isCollectionLike().not()
    }

    /**
     * Data class equality only covers the constructor properties when the compiler generated `equals`. An `equals`
     * written in the class, or a final one inherited from a superclass (which stops Kotlin from generating one),
     * may compare fewer fields than the ones asserted.
     */
    private fun ClassDescriptor.hasGeneratedEquals(): Boolean {
        val equalsFunctions = unsubstitutedMemberScope
            .getContributedFunctions(Name.identifier("equals"), NoLookupLocation.FROM_IDE)
            .filter { it.valueParameters.size == 1 }
        return equalsFunctions.isNotEmpty() && equalsFunctions.all { it.kind == CallableMemberDescriptor.Kind.SYNTHESIZED }
    }

    private fun VariableDescriptor.primaryConstructorProperties(): Set<String> =
        (type.constructor.declarationDescriptor as? ClassDescriptor)
            ?.unsubstitutedPrimaryConstructor?.valueParameters.orEmpty()
            .map { it.name.asString() }
            .toSet()

    private fun KotlinType.isCollectionLike(): Boolean = supertypes().any {
        val name = it.constructor.declarationDescriptor?.fqNameSafe?.asString()
        name == "kotlin.collections.Iterable" || name == "kotlin.collections.Map" || name == "kotlin.CharSequence"
    }

    /** `assertEquals(expected, x.property)` on [target], returning the property name and the call. */
    private fun KtExpression.fieldAssertion(target: VariableDescriptor): Pair<String, KtCallExpression>? {
        val call = asCall() ?: return null
        if (call.assertionName() != "assertEquals") return null
        val descriptor = call.getResolvedCall(bindingContext)?.resultingDescriptor ?: return null
        if (descriptor.valueParameters.any { it.name.asString() in TOLERANCE_PARAMETERS }) return null
        val arguments = call.valueArguments
        if (arguments.size < 2 || arguments[0].isNamed() || arguments[1].isNamed()) return null
        val actual = arguments[1].getArgumentExpression() as? KtDotQualifiedExpression ?: return null
        val receiver = actual.receiverExpression.unwrapNotNullAssertion() as? KtNameReferenceExpression ?: return null
        if (bindingContext[BindingContext.REFERENCE_TARGET, receiver] != target) return null
        val property = actual.selectorExpression as? KtNameReferenceExpression ?: return null
        if (bindingContext[BindingContext.REFERENCE_TARGET, property] !is PropertyDescriptor) return null
        // Data class equality only covers primary constructor properties.
        if (property.getReferencedName() !in target.primaryConstructorProperties()) return null
        return property.getReferencedName() to call
    }

    private fun KtCallExpression.assertionName(): String? {
        val callee = getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() ?: return null
        return when (callee) {
            "org.junit.jupiter.api.Assertions.assertNotNull", "kotlin.test.assertNotNull" -> "assertNotNull"
            "org.junit.jupiter.api.Assertions.assertEquals", "kotlin.test.assertEquals" -> "assertEquals"
            else -> null
        }
    }

    private companion object {
        val TOLERANCE_PARAMETERS = setOf("absoluteTolerance", "tolerance", "delta")
    }

    private fun KtExpression.unwrapNotNullAssertion(): KtExpression =
        if (this is KtPostfixExpression && operationToken == KtTokens.EXCLEXCL) baseExpression ?: this else this

    private fun KtExpression.asCall(): KtCallExpression? = when (this) {
        is KtCallExpression -> this
        is KtDotQualifiedExpression -> selectorExpression as? KtCallExpression
        else -> null
    }
}
