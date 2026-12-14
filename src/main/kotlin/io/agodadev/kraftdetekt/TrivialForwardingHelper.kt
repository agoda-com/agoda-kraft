package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.CodeSmell
import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Debt
import io.gitlab.arturbosch.detekt.api.Entity
import io.gitlab.arturbosch.detekt.api.Issue
import io.gitlab.arturbosch.detekt.api.Rule
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.ConstructorDescriptor
import org.jetbrains.kotlin.descriptors.PackageFragmentDescriptor
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.incremental.components.NoLookupLocation
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall

private const val TRIVIAL_FORWARDING_HELPER = "'%s' only forwards its parameters to '%s', so readers must follow an extra call to see what runs. Consider calling '%s' directly, or remove '%s' if unused."

@RequiresTypeResolution
class TrivialForwardingHelper(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG015: This rule detects private functions that only forward their parameters and have at most one reference in the file. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG015.md",
        Debt.FIVE_MINS,
    )

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        val name = function.name ?: return
        if (!function.hasModifier(KtTokens.PRIVATE_KEYWORD) || function.hasExcludedShape()) return

        val parameters = function.valueParameters
        if (parameters.isEmpty() || parameters.any { it.hasDefaultValue() || it.isVarArg }) return
        val parameterNames = parameters.map { it.name ?: return }

        val call = function.forwardedExpression() ?: return
        val callee = call.callee() ?: return
        if (callee == name && (call.receiver == null || call.receiver is KtThisExpression)) return
        val arguments = call.call.valueArguments
        if (call.call.typeArguments.isNotEmpty() || arguments.size != parameters.size) return
        val forwarded = arguments.map { argument ->
            if (argument.isNamed() || argument.getSpreadElement() != null) return
            (argument.getArgumentExpression() as? KtNameReferenceExpression)?.getReferencedName()
        }
        if (forwarded != parameterNames) return
        if (call.receiverNames()?.none { it in parameterNames } != true) return
        if (!call.call.hasOnlyOneCandidate()) return
        val wrapperType = bindingContext[BindingContext.FUNCTION, function]?.returnType ?: return
        val targetType = call.call.getResolvedCall(bindingContext)?.resultingDescriptor?.returnType ?: return
        if (wrapperType != targetType) return

        val references = function.containingKtFile.collectDescendantsOfType<KtNameReferenceExpression>()
            .count { it.getReferencedName() == name && !PsiTreeUtil.isAncestor(function, it, true) }
        if (references > 1) return

        val message = TRIVIAL_FORWARDING_HELPER.format(name, callee, callee, name)
        report(CodeSmell(issue, Entity.from(function), message.withRuleGuide("AG015")))
    }

    /**
     * Inlining the helper re-runs overload resolution with the caller's argument types, which can pick a
     * different overload than the one the helper picks. Only report when the target has no same-named overload
     * in its own class or package, so the direct call is guaranteed to resolve to the same function. Overloads
     * that live elsewhere (imports, extensions, subclasses of the receiver) cannot be seen from here.
     */
    private fun KtCallExpression.hasOnlyOneCandidate(): Boolean {
        val target = getResolvedCall(bindingContext)?.resultingDescriptor?.original ?: return false
        // A generic target can need the wrapper's declared return type to infer its type arguments, which the
        // direct call no longer has.
        if (target.typeParameters.isNotEmpty()) return false
        if (target is ConstructorDescriptor) {
            return target.constructedClass.declaredTypeParameters.isEmpty() && target.constructedClass.constructors.size == 1
        }
        val siblings = when (val owner = target.containingDeclaration) {
            is ClassDescriptor -> owner.unsubstitutedMemberScope.getContributedFunctions(target.name, NoLookupLocation.FROM_IDE)
            is PackageFragmentDescriptor -> owner.getMemberScope().getContributedFunctions(target.name, NoLookupLocation.FROM_IDE)
            else -> return false
        }
        return siblings.size == 1
    }

    private fun KtNamedFunction.hasExcludedShape(): Boolean =
        typeParameters.isNotEmpty() ||
            receiverTypeReference != null ||
            annotationEntries.isNotEmpty() ||
            EXCLUDED_MODIFIERS.any { hasModifier(it) }

    private fun KtNamedFunction.forwardedExpression(): Forwarded? {
        val body = bodyExpression ?: return null
        val expression = if (body is KtBlockExpression) {
            val statement = body.statements.singleOrNull() as? KtReturnExpression ?: return null
            if (statement.getLabelName() != null) return null
            statement.returnedExpression
        } else {
            body
        }
        return when (expression) {
            is KtCallExpression -> Forwarded(expression, null)
            is KtDotQualifiedExpression ->
                (expression.selectorExpression as? KtCallExpression)?.let { Forwarded(it, expression.receiverExpression) }
            else -> null
        }
    }

    private class Forwarded(val call: KtCallExpression, val receiver: KtExpression?) {
        fun callee(): String? = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

        /** Simple names used by the receiver, or null when the receiver is more than a plain name chain. */
        fun receiverNames(): List<String>? = when (receiver) {
            null -> emptyList()
            else -> receiver.names()
        }

        private fun KtExpression.names(): List<String>? = when (this) {
            is KtThisExpression -> emptyList()
            is KtNameReferenceExpression -> listOf(getReferencedName())
            is KtDotQualifiedExpression -> {
                val selector = selectorExpression as? KtNameReferenceExpression
                val left = receiverExpression.names()
                if (selector == null || left == null) null else left + selector.getReferencedName()
            }
            else -> null
        }
    }

    private companion object {
        val EXCLUDED_MODIFIERS = listOf(
            KtTokens.OVERRIDE_KEYWORD,
            KtTokens.OPERATOR_KEYWORD,
            KtTokens.INLINE_KEYWORD,
            KtTokens.SUSPEND_KEYWORD,
            KtTokens.INFIX_KEYWORD,
            KtTokens.TAILREC_KEYWORD,
            KtTokens.EXTERNAL_KEYWORD,
            KtTokens.ABSTRACT_KEYWORD,
        )
    }
}
