package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.*
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.resolve.bindingContextUtil.isUsedAsExpression
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.types.typeUtil.isNothing
import org.jetbrains.kotlin.types.typeUtil.isUnit

private const val IGNORED_RETURN_VALUE = "The return value of %s is discarded. Use the result, or suppress this finding if you only need the side effect."

class IgnoredReturnValueRule(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "A call whose result is thrown away can hide an error or a lost value. Use the result, or suppress the finding where only the side effect matters.".withRuleGuide("AG001"),
        Debt.FIVE_MINS
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)

        if (expression.calleeExpression is KtConstructorCalleeExpression || isWithinThrowExpression(expression)) {
            return
        }

        val function = expression.getResolvedCall(bindingContext)?.resultingDescriptor ?: return
        val returnType = function.returnType ?: return

        if (returnType.isUnit() || returnType.isNothing()) return
        if (function.annotations.any { it.fqName?.shortName()?.asString() == "CanIgnoreReturnValue" }) return

        // The selector's result is the result of the full qualified call, not its receiver.
        val parent = expression.parent as? KtQualifiedExpression
        val result = if (parent?.selectorExpression == expression) parent else expression
        if (!result.isUsedAsExpression(bindingContext)) {
            reportIgnoredReturnValue(expression)
        }
    }

    private fun isWithinThrowExpression(expression: KtExpression): Boolean {
        var current: PsiElement? = expression
        while (current != null && current !is KtFunction) {
            if (current is KtThrowExpression) {
                return true
            }
            current = current.parent
        }
        return false
    }

    private fun reportIgnoredReturnValue(expression: KtCallExpression) {
        val callee = (expression.calleeExpression as? KtNameReferenceExpression)?.text?.trim('`')
        val call = callee?.let { "`$it`" } ?: "this call"
        val message = IGNORED_RETURN_VALUE.format(call)
        report(CodeSmell(issue, Entity.from(expression), message.withRuleGuide("AG001")))
    }
}