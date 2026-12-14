package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.CallableDescriptor
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.descriptors.ReceiverParameterDescriptor
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.resolve.scopes.receivers.ExpressionReceiver
import org.jetbrains.kotlin.resolve.scopes.receivers.ImplicitReceiver
import org.jetbrains.kotlin.resolve.scopes.receivers.ReceiverValue

private const val MANUAL_SEMAPHORE_HANDLING = "This code pairs acquire() with a manual release() in finally. Use withPermit around the protected work to keep the permit lifecycle in one place and release it automatically, even on failure."

@RequiresTypeResolution
class ManualSemaphoreHandling(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG008: This rule detects Semaphore.acquire() followed by a try block that releases the semaphore in finally. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG008.md",
        Debt.FIVE_MINS,
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.resolvedName() != ACQUIRE) return

        val statement: KtExpression = (expression.parent as? KtQualifiedExpression)
            ?.takeIf { it.selectorExpression == expression } ?: expression
        // `gate?.acquire()` does nothing for a null gate, but `gate?.withPermit { }` would skip the body too.
        if (statement is KtSafeQualifiedExpression) return
        val block = statement.parent as? KtBlockExpression ?: return
        val receiver = expression.receiverKey() ?: return

        val following = block.statements.let { it.drop(it.indexOf(statement) + 1) }
        val tryIndex = following.indexOfFirst { it is KtTryExpression && it.releases(receiver) }
        if (tryIndex < 0) return
        // With several acquires before the try, only the last one is protected by the finally. Wrapping the
        // earlier ones in `withPermit` would release a permit the caller may expect to keep holding.
        if (following.take(tryIndex).any { it.isAcquireOn(receiver) }) return

        report(CodeSmell(issue, Entity.from(expression), MANUAL_SEMAPHORE_HANDLING.withRuleGuide("AG008")))
    }

    private fun KtTryExpression.releases(receiver: List<DeclarationDescriptor>?): Boolean =
        finallyBlock?.finalExpression?.statements.orEmpty().any { statement ->
            val call = statement.asCall()
            call != null && call.resolvedName() == RELEASE && call.receiverKey() == receiver
        }

    private fun KtExpression.isAcquireOn(receiver: List<DeclarationDescriptor>): Boolean {
        val call = asCall() ?: return false
        return call.resolvedName() == ACQUIRE && call.receiverKey() == receiver
    }

    private fun KtExpression.asCall(): KtCallExpression? = when (this) {
        is KtCallExpression -> this
        is KtSafeQualifiedExpression -> null
        is KtQualifiedExpression -> selectorExpression as? KtCallExpression
        else -> null
    }

    private fun KtCallExpression.resolvedName(): String? =
        getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()

    /**
     * Identifies the semaphore a call is made on from what the compiler resolved: the descriptor of the receiver
     * it is read through (a class or lambda for an implicit receiver or `this`) followed by the properties it is
     * read through. Returns `null` when the identity cannot be established, such as for receivers that involve
     * calls, so such pairs are skipped rather than guessed.
     */
    private fun KtCallExpression.receiverKey(): List<DeclarationDescriptor>? {
        val resolved = getResolvedCall(bindingContext) ?: return null
        return (resolved.dispatchReceiver ?: resolved.extensionReceiver)?.key()
    }

    private fun ReceiverValue.key(): List<DeclarationDescriptor>? = when (this) {
        is ImplicitReceiver -> listOf(declarationDescriptor)
        is ExpressionReceiver -> expression.key()
        else -> null
    }

    private fun KtExpression.key(): List<DeclarationDescriptor>? = when (this) {
        is KtThisExpression -> bindingContext[BindingContext.REFERENCE_TARGET, instanceReference]
            ?.let { target -> listOf((target as? ReceiverParameterDescriptor)?.containingDeclaration ?: target) }
        is KtNameReferenceExpression -> propertyKey()
        is KtDotQualifiedExpression -> (selectorExpression as? KtNameReferenceExpression)?.propertyKey()
        else -> null
    }

    private fun KtNameReferenceExpression.propertyKey(): List<DeclarationDescriptor>? {
        val resolved = getResolvedCall(bindingContext) ?: return null
        if (!resolved.resultingDescriptor.isStableReference()) return null
        val owner = resolved.dispatchReceiver ?: resolved.extensionReceiver
        val ownerKey = if (owner == null) emptyList() else owner.key() ?: return null
        return ownerKey + resolved.resultingDescriptor
    }

    /**
     * A descriptor chain only identifies the same semaphore when every link always yields the same object between
     * the two calls: no `var`, no custom getter or delegate, and no property that a subclass could override.
     */
    private fun CallableDescriptor.isStableReference(): Boolean = when (this) {
        is PropertyDescriptor ->
            !isVar && !isDelegated && getter?.isDefault != false && modality == Modality.FINAL
        is VariableDescriptor -> !isVar
        else -> false
    }

    private companion object {
        const val ACQUIRE = "kotlinx.coroutines.sync.Semaphore.acquire"
        const val RELEASE = "kotlinx.coroutines.sync.Semaphore.release"
    }
}
