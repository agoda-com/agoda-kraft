package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.bindingContextUtil.isUsedAsExpression
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val MANUAL_EXCEPTION_ASSERTION = "This test uses try/catch and fail() to check for an exception, which mixes the tested call with the assertion's control flow. Use %s to show exactly which call must throw and which exception is expected, then assert details on the returned exception."

@RequiresTypeResolution
class ManualExceptionAssertion(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG002: This rule detects tests that use try/catch and fail() to assert an exception. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG002.md",
        Debt.FIVE_MINS,
    )

    override fun visitTryExpression(expression: KtTryExpression) {
        super.visitTryExpression(expression)
        if (expression.finallyBlock != null || expression.isUsedAsExpression(bindingContext)) return
        val catch = expression.catchClauses.singleOrNull() ?: return
        val typeReference = catch.catchParameter?.typeReference ?: return
        val type = bindingContext[BindingContext.TYPE, typeReference] ?: return
        if (type.supertypes().none { it.constructor.declarationDescriptor?.fqNameSafe?.asString() == "java.lang.Exception" }) {
            return
        }

        val statements = expression.tryBlock.statements
        if (statements.size != 2 || statements.first().asCall() == null) return
        val framework = when (statements.last().resolvedName()) {
            "org.junit.jupiter.api.Assertions.fail", "org.junit.jupiter.api.fail" -> "org.junit.jupiter.api.Assertions."
            "kotlin.test.fail" -> "kotlin.test."
            else -> return
        }
        val assertions = (catch.catchBody as? KtBlockExpression)?.statements ?: return
        if (assertions.isEmpty() || assertions.any { it.resolvedName()?.startsWith("${framework}assert") != true }) return

        val helper = if (framework == "kotlin.test.") "assertFailsWith" else "assertThrows"
        val message = MANUAL_EXCEPTION_ASSERTION.format(helper)
        report(CodeSmell(issue, Entity.from(expression), message.withRuleGuide("AG002")))
    }

    private fun KtExpression.resolvedName(): String? =
        asCall()?.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()

    private fun KtExpression.asCall(): KtCallExpression? = when (this) {
        is KtCallExpression -> this
        is KtDotQualifiedExpression -> selectorExpression as? KtCallExpression
        else -> null
    }
}
