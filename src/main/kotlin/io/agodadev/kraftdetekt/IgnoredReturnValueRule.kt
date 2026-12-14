package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.*
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.resolve.bindingContextUtil.isUsedAsExpression
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.types.typeUtil.isNothing
import org.jetbrains.kotlin.types.typeUtil.isUnit

private const val IGNORED_RETURN_VALUE = "The return value of this function call is ignored."

class IgnoredReturnValueRule(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "AG001: This rule reports when a function call's return value is ignored. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG001.md",
        Debt.FIVE_MINS
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)

        if (expression.calleeExpression is KtConstructorCalleeExpression || isWithinThrowExpression(expression)) {
            return
        }

        val resolvedCall = expression.getResolvedCall(bindingContext) ?: return
        val returnType = resolvedCall.resultingDescriptor.returnType ?: return

        if (returnType.isUnit() || returnType.isNothing()) return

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

    private fun reportIgnoredReturnValue(expression: KtExpression) {
        report(CodeSmell(issue, Entity.from(expression), IGNORED_RETURN_VALUE.withRuleGuide("AG001")))
    }
}