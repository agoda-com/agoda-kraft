package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

private const val SINGLE_USE_PRIVATE_EXTENSION = "Private extension '%s' has one reference in this file. Extension syntax can make the call look like part of the receiver's API even though it is file-local. Consider a regular helper or inline the code if that makes the call easier to follow."

/**
 * Reports a top-level private extension function that is referenced from exactly one place in its file.
 *
 * References are counted by simple name, so the rule is purely syntactic: a same-named function or property
 * elsewhere in the file counts as another reference, which only makes the rule report less.
 */
class PrivateFileLocalExtension(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG020: This rule detects private top-level extensions with one reference outside their own body in the same file. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG020.md",
        Debt.FIVE_MINS,
    )

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val candidates = file.declarations.filterIsInstance<KtNamedFunction>().filter { it.isCandidate() }
        if (candidates.isEmpty()) return
        val references = file.collectDescendantsOfType<KtNameReferenceExpression>()
        for (function in candidates) {
            val name = function.name ?: continue
            // Calls from the function's own body (recursion) do not make it shared.
            val count = references.count { it.getReferencedName() == name && !function.textRange.contains(it.textRange) }
            if (count != 1) continue
            val message = SINGLE_USE_PRIVATE_EXTENSION.format(name)
            report(CodeSmell(issue, Entity.from(function.nameIdentifier ?: function), message.withRuleGuide("AG020")))
        }
    }

    private fun KtNamedFunction.isCandidate(): Boolean =
        hasModifier(KtTokens.PRIVATE_KEYWORD) &&
            receiverTypeReference != null &&
            !hasModifier(KtTokens.OPERATOR_KEYWORD) &&
            !hasModifier(KtTokens.INFIX_KEYWORD) &&
            typeParameters.none { it.hasModifier(KtTokens.REIFIED_KEYWORD) }
}
