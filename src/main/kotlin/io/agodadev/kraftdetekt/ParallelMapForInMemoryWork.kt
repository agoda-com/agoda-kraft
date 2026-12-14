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
import org.jetbrains.kotlin.descriptors.CallableDescriptor
import org.jetbrains.kotlin.descriptors.FunctionDescriptor
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val PARALLEL_MAP_FOR_IN_MEMORY_WORK = "The lambda passed to '%s' has no detected suspending or blocking calls, so scheduling parallel work can cost more than the in-memory transformation. Consider using a plain map."

@RequiresTypeResolution
class ParallelMapForInMemoryWork(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Performance,
        "AG013: This rule detects configured parallel map helpers whose lambda has no detected suspending or blocking calls. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG013.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Names of the parallel map helper functions to check. An empty list checks nothing.")
    private val functionNames: List<String> by config(listOf("parallelMap", "pmap"))

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = expression.calleeExpression?.text ?: return
        if (name !in functionNames) return
        if (expression.getResolvedCall(bindingContext) == null) return

        val lambdas = (expression.lambdaArguments.map { it.getLambdaExpression() } +
            expression.valueArguments.mapNotNull { it.getArgumentExpression() as? KtLambdaExpression }).distinct()
        val lambda = lambdas.singleOrNull() ?: return
        if (lambda.bodyExpression?.statements.isNullOrEmpty()) return
        if (lambda.hasUnclassifiedCall()) return

        val message = PARALLEL_MAP_FOR_IN_MEMORY_WORK.format(name)
        report(CodeSmell(issue, Entity.from(expression), message.withRuleGuide("AG013")))
    }

    /** Calls outside this small set of built-in operations may hide blocking work. */
    private fun KtLambdaExpression.hasUnclassifiedCall(): Boolean =
        collectDescendantsOfType<KtElement>().any { element ->
            val descriptor = element.getResolvedCall(bindingContext)?.resultingDescriptor
            when (descriptor) {
                null -> element is KtCallExpression
                is FunctionDescriptor -> descriptor.isSuspend || !descriptor.isRecognizedOperation()
                is PropertyDescriptor -> !descriptor.isRecognizedOperation()
                else -> false // Reading a parameter or local variable is not a call to its getter.
            }
        }

    private fun CallableDescriptor.isRecognizedOperation(): Boolean =
        containingDeclaration.fqNameSafe.asString() in BUILTIN_VALUE_TYPES ||
            fqNameSafe.asString() in STRING_CASE_OPERATIONS

    private companion object {
        val BUILTIN_VALUE_TYPES = setOf(
            "kotlin.Boolean", "kotlin.Byte", "kotlin.Short", "kotlin.Int", "kotlin.Long",
            "kotlin.Float", "kotlin.Double", "kotlin.Char", "kotlin.String",
        )
        val STRING_CASE_OPERATIONS = setOf("kotlin.text.lowercase", "kotlin.text.uppercase")
    }
}
