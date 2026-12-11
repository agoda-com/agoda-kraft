package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

@RequiresTypeResolution
class DecimalToDoubleToString(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        "Do not convert a BigDecimal to Double or Float just to render it as text.",
        Debt.FIVE_MINS,
    )

    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)
        val toStringCall = expression.selectorExpression as? KtCallExpression ?: return
        if (toStringCall.calleeExpression?.text != "toString" || toStringCall.valueArguments.isNotEmpty()) return
        if (toStringCall.lambdaArguments.isNotEmpty()) return

        val conversion = expression.receiverExpression.unwrapParentheses() as? KtDotQualifiedExpression ?: return
        val conversionCall = conversion.selectorExpression as? KtCallExpression ?: return
        val conversionName = conversionCall.calleeExpression?.text
        if (conversionName != "toDouble" && conversionName != "toFloat") return
        if (conversionCall.valueArguments.isNotEmpty()) return

        val target = conversionCall.getResolvedCall(bindingContext)?.resultingDescriptor ?: return
        if (target.name.asString() != conversionName) return
        val decimal = bindingContext.getType(conversion.receiverExpression)
            ?.constructor?.declarationDescriptor?.fqNameSafe?.asString()
        if (decimal != "java.math.BigDecimal") return

        val message = "Converting a BigDecimal with $conversionName() before toString() loses precision; " +
            "use toPlainString() or a decimal formatter."
        report(CodeSmell(issue, Entity.from(expression), message))
    }

    private fun KtExpression.unwrapParentheses(): KtExpression {
        var current = this
        while (current is KtParenthesizedExpression) current = current.expression ?: return current
        return current
    }
}
