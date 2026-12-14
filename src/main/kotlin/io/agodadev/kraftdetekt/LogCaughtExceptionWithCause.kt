package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.checker.KotlinTypeChecker
import org.jetbrains.kotlin.types.typeUtil.builtIns
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable

private const val CAUGHT_EXCEPTION_WITHOUT_THROWABLE = "This SLF4J %s call logs the message from '%s' without a throwable as the final argument, so the log won't show where the exception was thrown. Pass '%s' as the final argument to include its stack trace."

@RequiresTypeResolution
class LogCaughtExceptionWithCause(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.CodeSmell,
        "AG004: This rule detects SLF4J warn or error calls that log a caught exception's message without a final throwable argument. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG004.md",
        Debt.FIVE_MINS,
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val catchParameter = expression.getStrictParentOfType<KtCatchClause>()?.catchParameter ?: return
        val caught = bindingContext[BindingContext.VALUE_PARAMETER, catchParameter] ?: return
        val callee = expression.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()
        if (callee != "org.slf4j.Logger.warn" && callee != "org.slf4j.Logger.error") return

        val arguments = expression.valueArguments
        val last = arguments.lastOrNull() ?: return
        if (last.getSpreadElement() != null) return
        val lastType = last.getArgumentExpression()?.let(bindingContext::getType) ?: return
        // SLF4J recognizes the final Throwable even when it is a formatting argument.
        if (KotlinTypeChecker.DEFAULT.isSubtypeOf(lastType.makeNotNullable(), lastType.builtIns.throwable.defaultType)) {
            return
        }
        if (arguments.none { it.getArgumentExpression()?.referencesCaughtMessage(caught) == true }) return

        val level = callee.substringAfterLast('.')
        val name = catchParameter.name
        val message = CAUGHT_EXCEPTION_WITHOUT_THROWABLE.format(level, name, name)
        report(CodeSmell(issue, Entity.from(expression), message.withRuleGuide("AG004")))
    }

    private fun KtExpression.referencesCaughtMessage(caught: VariableDescriptor): Boolean {
        fun KtQualifiedExpression.matches(): Boolean {
            val property = selectorExpression as? KtNameReferenceExpression ?: return false
            val name = property.getReferencedName()
            if (name != "message" && name != "localizedMessage") return false
            val receiver = receiverExpression as? KtNameReferenceExpression ?: return false
            return bindingContext[BindingContext.REFERENCE_TARGET, receiver] == caught
        }

        return (this is KtQualifiedExpression && matches()) ||
            collectDescendantsOfType<KtQualifiedExpression>().any { it.matches() }
    }
}
