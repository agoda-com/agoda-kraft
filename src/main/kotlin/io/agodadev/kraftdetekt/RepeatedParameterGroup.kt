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
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

private const val REPEATED_PARAMETER_GROUP = "Parameters (%s) are also declared by '%s', so changes to the group may need updates in several signatures. If they represent one concept, group them into a named data class."
private const val REPEATED_PARAMETER_GROUPS = "Function '%s' contains repeated parameter groups. Extract a shared type only for a group that represents one concept."

class RepeatedParameterGroup(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Maintainability,
        "AG019: This rule detects groups of consecutive parameters repeated across functions in the same file. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG019.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Smallest number of consecutive parameters that counts as a repeated group.")
    private val minParameters: Int by config(3)

    @Configuration("Number of functions in one file that must declare the same group before it is reported.")
    private val minOccurrences: Int by config(2)

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val size = minParameters.coerceAtLeast(1)
        val occurrences = minOccurrences.coerceAtLeast(2)

        val functions = file.collectDescendantsOfType<KtNamedFunction>()
            .filter { it.name != null && !it.hasModifier(KtTokens.OVERRIDE_KEYWORD) }
            .map { Signature(it, it.valueParameters.map { parameter -> parameter.key() }) }
            .filter { it.parameters.size >= size }

        // Every window of `size` parameters, mapped to the first function of each distinct name declaring it.
        val windows = linkedMapOf<List<String>, MutableList<Signature>>()
        for (signature in functions) {
            for (start in 0..signature.parameters.size - size) {
                val declaring = windows.getOrPut(signature.parameters.subList(start, start + size)) { mutableListOf() }
                if (declaring.none { it.function.name == signature.function.name }) declaring += signature
            }
        }

        val shared = windows.filterValues { it.size >= occurrences }
        for (signature in functions) {
            val covered = sortedSetOf<Int>()
            val origins = mutableSetOf<Signature>()
            for ((window, declaring) in shared) {
                if (declaring.first() == signature || signature !in declaring) continue
                origins += declaring.first()
                signature.parameters.indices.filter { start ->
                    start + size <= signature.parameters.size && signature.parameters.subList(start, start + size) == window
                }.forEach { start -> covered += start until start + size }
            }
            if (origins.isEmpty()) continue
            val origin = origins.singleOrNull()
            val message = if (origin == null) {
                REPEATED_PARAMETER_GROUPS.format(signature.function.name)
            } else {
                val names = covered.map { signature.function.valueParameters[it].name }
                REPEATED_PARAMETER_GROUP.format(names.joinToString(), origin.function.name)
            }
            report(
                CodeSmell(
                    issue,
                    Entity.from(signature.function.nameIdentifier ?: signature.function),
                    message.withRuleGuide("AG019"),
                ),
            )
        }
    }

    private fun org.jetbrains.kotlin.psi.KtParameter.key(): String {
        val type = typeReference?.text.orEmpty().filterNot { it.isWhitespace() }
        val vararg = if (isVarArg) "vararg " else ""
        return "$name:$vararg$type"
    }

    private class Signature(val function: KtNamedFunction, val parameters: List<String>)
}
