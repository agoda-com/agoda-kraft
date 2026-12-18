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

private const val MANUAL_EXCEPTION_ASSERTION = "try/catch with fail() doesn't say which call must throw, and the test still passes if another line throws the same exception. Wrap the one call in %s and assert on the exception it returns."

@RequiresTypeResolution
class ManualExceptionAssertion(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "A test that expects an exception with try/catch and fail() doesn't say which call must throw, and passes if another line throws. Use assertThrows or assertFailsWith.".withRuleGuide("AG002"),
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
