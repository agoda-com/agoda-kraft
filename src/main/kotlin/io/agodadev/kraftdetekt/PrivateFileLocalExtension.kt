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
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.BindingContext

private const val SINGLE_USE_PRIVATE_EXTENSION = "Private extension '%s' is used once in this file, so readers have to jump to it and may take it for part of the receiver's API. Inline it or make it a regular function."

/** Reports a top-level private extension function with exactly one resolved reference outside its body. */
@RequiresTypeResolution
class PrivateFileLocalExtension(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "A private extension used once makes readers jump to it and looks like part of the receiver's API. Inline it or use a regular function.".withRuleGuide("AG020"),
        Debt.FIVE_MINS,
    )

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val candidates = file.declarations.filterIsInstance<KtNamedFunction>().filter { it.isCandidate() }
        if (candidates.isEmpty()) return
        val references = file.collectDescendantsOfType<KtNameReferenceExpression>()
        for (function in candidates) {
            val name = function.name ?: continue
            val target = bindingContext[BindingContext.FUNCTION, function]?.original ?: continue
            val count = references.count {
                !function.textRange.contains(it.textRange) &&
                    bindingContext[BindingContext.REFERENCE_TARGET, it]?.original == target
            }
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
