package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val EAGER_LOG_FORMATTING = "This SLF4J %s message is built with a string template or '+', so it is formatted even when %s logging is off, and log tools can't group it by template. Use '{}' placeholders and pass the values as arguments."

@RequiresTypeResolution
class InterpolatedLogMessage(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "An SLF4J message built with a string template or '+' is formatted even when the level is off, and can't be grouped by template. Use '{}' placeholders.".withRuleGuide("AG007"),
        Debt.FIVE_MINS,
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val resolvedCall = expression.getResolvedCall(bindingContext) ?: return
        val callee = resolvedCall.resultingDescriptor.fqNameSafe.asString()
        val level = callee.removePrefix("org.slf4j.Logger.")
        if (!callee.startsWith("org.slf4j.Logger.") || level !in LEVELS) return

        val parameters = resolvedCall.resultingDescriptor.valueParameters
        val firstType = parameters.firstOrNull()?.type?.constructor?.declarationDescriptor?.fqNameSafe?.asString()
        val messageIndex = if (firstType == "org.slf4j.Marker") 1 else 0
        val message = resolvedCall.valueArgumentsByIndex
            ?.getOrNull(messageIndex)?.arguments?.singleOrNull()?.getArgumentExpression() ?: return
        if (!message.isBuiltAtRuntime()) return

        val advice = EAGER_LOG_FORMATTING.format(level, level)
        report(CodeSmell(issue, Entity.from(expression), advice.withRuleGuide("AG007")))
    }

    private fun KtExpression.isBuiltAtRuntime(): Boolean {
        val expression = KtPsiUtil.deparenthesize(this) ?: return false
        if (bindingContext[BindingContext.COMPILE_TIME_VALUE, expression] != null) return false
        return when (expression) {
            is KtStringTemplateExpression -> expression.entries.any { it is KtStringTemplateEntryWithExpression }
            is KtBinaryExpression ->
                expression.operationToken == KtTokens.PLUS &&
                    bindingContext.getType(expression)?.constructor?.declarationDescriptor?.fqNameSafe?.asString() ==
                    "kotlin.String"
            else -> false
        }
    }

    private companion object {
        val LEVELS = setOf("trace", "debug", "info", "warn", "error")
    }
}
