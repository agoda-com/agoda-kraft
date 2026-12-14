package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtContainerNodeForControlStructureBody
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

private const val REDUNDANT_RETURN_VARIABLE = "'%s' is used only as the result, so the temporary adds a step between the expression and the returned value. Use the initializer directly if the name does not clarify the result."

class RedundantReturnVariable(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG016: This rule detects a local val whose only use is as the immediately returned result. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG016.md",
        Debt.FIVE_MINS,
    )

    override fun visitBlockExpression(expression: KtBlockExpression) {
        super.visitBlockExpression(expression)
        val statements = expression.statements
        if (statements.size < 2) return
        val declaration = statements[statements.size - 2] as? KtProperty ?: return
        if (!declaration.isRedundantCandidate()) return
        val name = declaration.name ?: return

        val last = statements.last()
        val usage = when {
            last is KtReturnExpression -> last.takeIf { it.getLabelName() == null }?.returnedExpression
            expression.isFunctionResult() -> last
            else -> null
        } as? KtNameReferenceExpression ?: return
        if (usage.getReferencedName() != name) return

        // Lambdas are skipped: a trailing value or a return there has different meaning.
        if (expression.getParentOfType<KtFunctionLiteral>(true) != null) return
        val function = expression.getParentOfType<KtNamedFunction>(true) ?: return
        val references = function.collectDescendantsOfType<KtNameReferenceExpression>()
            .count { it.getReferencedName() == name }
        if (references != 1) return

        val message = REDUNDANT_RETURN_VARIABLE.format(name)
        report(CodeSmell(issue, Entity.from(declaration), message.withRuleGuide("AG016")))
    }

    private fun KtProperty.isRedundantCandidate(): Boolean =
        isLocal && !isVar && modifierList == null && typeReference == null && initializer != null && !hasDelegate() &&
            receiverTypeReference == null && typeParameters.isEmpty()

    /**
     * True when the block's last expression becomes the value of an expression-bodied function or a `return`,
     * reached only through `if`, `when` and `try` branches. Lambdas and statement positions are not followed.
     */
    private fun KtBlockExpression.isFunctionResult(): Boolean {
        var current: PsiElement = this
        while (true) {
            val parent = current.parent ?: return false
            when (parent) {
                is KtContainerNodeForControlStructureBody -> {
                    val owner = parent.parent as? KtIfExpression ?: return false
                    if (owner.condition === current) return false
                    current = owner
                }
                is KtWhenEntry -> {
                    if (parent.expression !== current) return false
                    current = parent.parent as? KtWhenExpression ?: return false
                }
                is KtCatchClause -> current = parent.parent as? KtTryExpression ?: return false
                is KtTryExpression -> {
                    if (parent.tryBlock !== current) return false
                    current = parent
                }
                is KtNamedFunction -> return parent.bodyExpression === current && current !is KtBlockExpression
                is KtReturnExpression -> return parent.getLabelName() == null && parent.returnedExpression === current
                else -> return false
            }
        }
    }
}
