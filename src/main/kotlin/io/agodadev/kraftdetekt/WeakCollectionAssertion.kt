package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.com.intellij.psi.tree.IElementType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val NON_EMPTY_ASSERTION = "This assertion checks only whether the collection has elements. If you expect specific values, the wrong elements can still pass. Compare the expected contents with assertEquals or assertContentEquals."
private const val EMPTY_ASSERTION = "This assertion checks a boolean for emptiness, so it does not show the actual elements on failure. Compare the expected contents with assertEquals or assertContentEquals."
private const val JOINED_TEXT_ASSERTION = "This assertion searches joinToString() output, so it can match part of an element rather than an exact value. Assert the collection contents directly with assertEquals or assertContentEquals."

@RequiresTypeResolution
class WeakCollectionAssertion(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG006: This rule detects boolean assertions that check collection emptiness or search joined elements for a text fragment. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG006.md",
        Debt.FIVE_MINS,
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()
        if (callee !in ASSERTIONS) return

        val advice = expression.valueArguments
            .mapNotNull { it.getArgumentExpression() }
            .firstNotNullOfOrNull { it.weakCheckAdvice() } ?: return
        report(CodeSmell(issue, Entity.from(expression), advice.withRuleGuide("AG006")))
    }

    private fun KtExpression.weakCheckAdvice(): String? {
        val expression = KtPsiUtil.deparenthesize(this) ?: return null
        return when (expression) {
            is KtDotQualifiedExpression -> expression.emptinessAdvice() ?: expression.joinedTextAdvice()
            is KtBinaryExpression -> expression.sizeAdvice()
            else -> null
        }
    }

    private fun KtDotQualifiedExpression.emptinessAdvice(): String? {
        val call = selectorExpression as? KtCallExpression ?: return null
        if (call.valueArguments.isNotEmpty() || call.lambdaArguments.isNotEmpty()) return null
        val name = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        if (name != "isNotEmpty" && name != "isEmpty") return null
        if (call.getResolvedCall(bindingContext) == null || !receiverExpression.isCollectionLike()) return null
        return if (name == "isNotEmpty") NON_EMPTY_ASSERTION else EMPTY_ASSERTION
    }

    private fun KtBinaryExpression.sizeAdvice(): String? {
        val leftValue = left?.intLiteral()
        val rightValue = right?.intLiteral()
        val token = operationToken
        val (size, number, comparison) = when {
            leftValue == null && rightValue != null -> Triple(left, rightValue, token)
            leftValue != null && rightValue == null -> Triple(right, leftValue, token.mirrored())
            else -> return null
        }
        val sizeAccess = KtPsiUtil.deparenthesize(size) as? KtDotQualifiedExpression ?: return null
        val property = sizeAccess.selectorExpression as? KtNameReferenceExpression ?: return null
        if (property.getReferencedName() != "size") return null
        if (property.getResolvedCall(bindingContext) == null || !sizeAccess.receiverExpression.isCollectionLike()) {
            return null
        }
        return when {
            (comparison == KtTokens.GT && number == 0) ||
                (comparison == KtTokens.GTEQ && number == 1) ||
                (comparison == KtTokens.EXCLEQ && number == 0) -> NON_EMPTY_ASSERTION
            comparison == KtTokens.EQEQ && number == 0 -> EMPTY_ASSERTION
            else -> null
        }
    }

    private fun KtDotQualifiedExpression.joinedTextAdvice(): String? {
        val contains = selectorExpression as? KtCallExpression ?: return null
        if ((contains.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() != "contains") return null
        if (contains.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() != "kotlin.text.contains") {
            return null
        }
        val joined = KtPsiUtil.deparenthesize(receiverExpression) as? KtDotQualifiedExpression ?: return null
        val join = joined.selectorExpression as? KtCallExpression ?: return null
        if (join.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() != "kotlin.collections.joinToString") {
            return null
        }
        return JOINED_TEXT_ASSERTION
    }

    private fun KtExpression.isCollectionLike(): Boolean {
        val type = bindingContext.getType(this) ?: return false
        return (listOf(type) + type.supertypes()).any { it.isCollectionType() }
    }

    private fun KotlinType.isCollectionType(): Boolean =
        constructor.declarationDescriptor?.fqNameSafe?.asString() in COLLECTION_TYPES

    private fun KtExpression.intLiteral(): Int? =
        ((KtPsiUtil.deparenthesize(this) as? KtConstantExpression)?.takeIf { it.node.elementType == KtNodeTypes.INTEGER_CONSTANT })
            ?.text?.toIntOrNull()

    private fun IElementType.mirrored() = when (this) {
        KtTokens.LT -> KtTokens.GT
        KtTokens.GT -> KtTokens.LT
        KtTokens.LTEQ -> KtTokens.GTEQ
        KtTokens.GTEQ -> KtTokens.LTEQ
        else -> this
    }

    private companion object {
        val ASSERTIONS = setOf(
            "org.junit.jupiter.api.Assertions.assertTrue",
            "org.junit.jupiter.api.Assertions.assertFalse",
            "kotlin.test.assertTrue",
            "kotlin.test.assertFalse",
            "org.junit.Assert.assertTrue",
            "org.junit.Assert.assertFalse",
        )

        val COLLECTION_TYPES = setOf(
            "kotlin.collections.Collection",
            "kotlin.collections.Map",
            "kotlin.collections.Iterable",
            "kotlin.sequences.Sequence",
            "kotlin.Array",
            "kotlin.BooleanArray",
            "kotlin.ByteArray",
            "kotlin.CharArray",
            "kotlin.DoubleArray",
            "kotlin.FloatArray",
            "kotlin.IntArray",
            "kotlin.LongArray",
            "kotlin.ShortArray",
        )
    }
}
