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
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val NON_CONSTANT_TIME_COMPARISON = "This comparison of a secret, MAC, or signature stops at the first differing byte, so its duration can reveal the value. Decode hex or Base64 to bytes if needed, then compare with MessageDigest.isEqual."

/**
 * Flags a non-constant-time comparison of a secret, MAC, or signature.
 *
 * Type resolution is required so the byte array returned by `java.security.MessageDigest.digest`
 * or `javax.crypto.Mac.doFinal` is recognized when the name is not listed in `secretNameParts`.
 */
@RequiresTypeResolution
class ConstantTimeSecretComparison(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "Comparing a secret, MAC, or signature with equals stops at the first differing byte and can leak the value through timing. Compare the bytes with MessageDigest.isEqual.".withRuleGuide("AG022"),
        Debt.FIVE_MINS,
    )

    @Configuration("Comma-separated identifier parts that mark a value as a secret, MAC, or signature. Entries are trimmed and blank entries are ignored.")
    private val secretNameParts: String by config("hash,mac,signature,token,secret,apikey")

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        val token = expression.operationToken
        val operationName = expression.operationReference.getReferencedName()
        val isEquality = token == KtTokens.EQEQ || token == KtTokens.EXCLEQ
        val isNamedComparison = operationName in COMPARISON_NAMES
        if (!isEquality && !isNamedComparison) return
        val left = expression.left ?: return
        val right = expression.right ?: return
        if (isEquality && (left.isNullLiteral() || right.isNullLiteral())) return
        if (!left.isSensitive() && !right.isSensitive()) return
        report(CodeSmell(issue, Entity.from(expression), NON_CONSTANT_TIME_COMPARISON.withRuleGuide("AG022")))
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.isArraysEquals()) {
            if (expression.valueArguments.any { it.getArgumentExpression()?.isSensitive() == true }) {
                reportComparison(expression)
            }
            return
        }
        val callee = expression.calleeExpression as? KtNameReferenceExpression ?: return
        if (callee.getReferencedName() !in COMPARISON_NAMES) return
        if (expression.isEqualityCallWithNull()) return
        val operands = buildList {
            expression.receiverOperand()?.let(::add)
            expression.valueArguments.mapNotNullTo(this) { it.getArgumentExpression() }
        }
        if (operands.any { it.isSensitive() }) reportComparison(expression)
    }

    private fun KtCallExpression.isEqualityCallWithNull(): Boolean {
        val resolved = getResolvedCall(bindingContext) ?: return false
        if (resolved.resultingDescriptor.fqNameSafe.asString() !in NULL_AWARE_EQUALITY_METHODS) return false
        return resolved.valueArgumentsByIndex?.firstOrNull()?.arguments?.singleOrNull()
            ?.getArgumentExpression()?.isNullLiteral() == true
    }

    private fun reportComparison(expression: KtCallExpression) {
        val parent = expression.parent
        val reported = if (parent is KtQualifiedExpression && parent.selectorExpression == expression) parent else expression
        report(CodeSmell(issue, Entity.from(reported), NON_CONSTANT_TIME_COMPARISON.withRuleGuide("AG022")))
    }

    private fun KtCallExpression.receiverOperand(): KtExpression? {
        val qualified = parent as? KtQualifiedExpression ?: return null
        if (qualified.selectorExpression != this) return null
        val resolved = getResolvedCall(bindingContext)
        if (resolved != null && resolved.dispatchReceiver == null && resolved.extensionReceiver == null) return null
        return qualified.receiverExpression
    }

    private fun KtCallExpression.isArraysEquals(): Boolean =
        getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() == ARRAYS_EQUALS

    private fun KtExpression.isSensitive(): Boolean {
        val expression = unwrapParentheses()
        if (expression.isHashOrMacCall()) return true
        val name = expression.symbolName()
        if (name != null && name.matchesSecretPart()) return true
        return expression.referencesHashOrMacResult()
    }

    private fun KtExpression.symbolName(): String? = when (this) {
        is KtNameReferenceExpression -> getReferencedName()
        is KtCallExpression -> (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        is KtQualifiedExpression -> selectorExpression?.unwrapParentheses()?.symbolName()
        else -> null
    }

    private fun KtExpression.referencesHashOrMacResult(): Boolean {
        val reference = when (this) {
            is KtNameReferenceExpression -> this
            is KtQualifiedExpression -> selectorExpression?.unwrapParentheses() as? KtNameReferenceExpression
            else -> null
        } ?: return false
        val target = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? VariableDescriptor ?: return false
        if (target.isVar) return false
        val property = DescriptorToSourceUtils.descriptorToDeclaration(target) as? KtProperty ?: return false
        return property.initializer?.isHashOrMacCall() == true
    }

    private fun KtExpression.isHashOrMacCall(): Boolean {
        val expression = unwrapParentheses()
        val call = when (expression) {
            is KtCallExpression -> expression
            is KtQualifiedExpression -> expression.selectorExpression?.unwrapParentheses() as? KtCallExpression
            else -> null
        } ?: return false
        val descriptor = call.getResolvedCall(bindingContext)?.resultingDescriptor ?: return false
        if (descriptor.fqNameSafe.asString() !in HASH_OR_MAC_METHODS) return false
        val returnType = descriptor.returnType?.constructor?.declarationDescriptor?.fqNameSafe?.asString()
        return returnType == BYTE_ARRAY
    }

    private fun KtExpression.isNullLiteral(): Boolean {
        val expression = unwrapParentheses()
        return expression is KtConstantExpression && expression.node.elementType == KtNodeTypes.NULL
    }

    private fun KtExpression.unwrapParentheses(): KtExpression {
        var current = this
        while (current is KtParenthesizedExpression) {
            current = current.expression ?: return current
        }
        return current
    }

    private fun String.matchesSecretPart(): Boolean {
        val parts = secretNameParts.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return parts.any { containsAsWholeWord(it) }
    }

    private fun String.containsAsWholeWord(part: String): Boolean {
        if (part.isEmpty()) return false
        var from = 0
        while (from <= length - part.length) {
            val index = indexOf(part, from, ignoreCase = true)
            if (index < 0) return false
            val before = index == 0 || !this[index - 1].isLetter()
            val afterIndex = index + part.length
            val after = afterIndex == length || !this[afterIndex].isLetter()
            if (before && after) return true
            from = index + 1
        }
        return false
    }

    private companion object {
        val COMPARISON_NAMES = setOf("equals", "equalsIgnoreCase", "contentEquals")
        val NULL_AWARE_EQUALITY_METHODS = setOf(
            "kotlin.Any.equals",
            "kotlin.String.equals",
            "java.lang.String.equals",
            "java.lang.String.equalsIgnoreCase",
            "kotlin.text.equals",
            "kotlin.text.equalsIgnoreCase",
        )
        val HASH_OR_MAC_METHODS = setOf(
            "java.security.MessageDigest.digest",
            "javax.crypto.Mac.doFinal",
        )
        const val ARRAYS_EQUALS = "java.util.Arrays.equals"
        const val BYTE_ARRAY = "kotlin.ByteArray"
    }
}
