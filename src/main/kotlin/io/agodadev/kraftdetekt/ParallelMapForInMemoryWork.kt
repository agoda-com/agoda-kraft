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
import org.jetbrains.kotlin.descriptors.FunctionDescriptor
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
        if (lambda.mayWaitOnIo()) return

        val message = PARALLEL_MAP_FOR_IN_MEMORY_WORK.format(name)
        report(CodeSmell(issue, Entity.from(expression), message.withRuleGuide("AG013")))
    }

    /** True when the lambda calls a suspend function, a known blocking API, or something that cannot be resolved. */
    private fun KtLambdaExpression.mayWaitOnIo(): Boolean =
        collectDescendantsOfType<KtElement>().any { element ->
            val resolved = element.getResolvedCall(bindingContext)
            if (resolved == null) {
                element is KtCallExpression
            } else {
                val descriptor = resolved.resultingDescriptor
                (descriptor as? FunctionDescriptor)?.isSuspend == true ||
                    descriptor.fqNameSafe.asString().isBlockingApi()
            }
        }

    private fun String.isBlockingApi(): Boolean =
        BLOCKING_PREFIXES.any { startsWith(it) } || this in BLOCKING_CALLS

    private companion object {
        val BLOCKING_PREFIXES = listOf(
            "java.io.",
            "java.net.",
            "java.sql.",
            "java.nio.file.",
            "java.nio.channels.",
            "java.util.concurrent.",
            "kotlin.io.",
        )
        val BLOCKING_CALLS = setOf("java.lang.Thread.sleep", "java.lang.Thread.join", "kotlin.concurrent.thread")
    }
}
