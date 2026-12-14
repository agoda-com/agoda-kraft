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
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.KtWhenConditionInRange
import org.jetbrains.kotlin.psi.psiUtil.anyDescendantOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val LINEAR_LOOKUP_IN_LOOP = "Linear lookup '%s' can scan '%s' on each loop iteration, so the work grows with both collection sizes. Consider building a Set for membership checks or a Map for key-based lookups before the loop."

@RequiresTypeResolution
class LookupInLoop(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Performance,
        "AG011: This rule detects linear lookups inside a loop on collections declared outside that loop. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG011.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Names of the linear lookup functions to check. 'contains' also covers the 'in' operator.")
    private val functionNames: List<String> by config(
        listOf("firstOrNull", "first", "find", "singleOrNull", "indexOfFirst", "contains"),
    )

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = expression.calleeExpression?.text ?: return
        if (name !in functionNames || expression.valueArguments.isEmpty()) return
        if (name == CONTAINS && expression.valueArguments.size != 1) return
        val qualified = expression.parent as? KtQualifiedExpression ?: return
        if (qualified.selectorExpression != expression) return
        if (name == CONTAINS) {
            if (!expression.isStandardContains()) return
        } else if (!expression.isKotlinCall()) return
        checkLookup(qualified, qualified.receiverExpression, name)
    }

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        if (CONTAINS !in functionNames) return
        val token = expression.operationToken
        if (token != KtTokens.IN_KEYWORD && token != KtTokens.NOT_IN) return
        if (!expression.operationReference.isStandardContains()) return
        checkLookup(expression, expression.right, "in")
    }

    override fun visitWhenConditionInRange(condition: KtWhenConditionInRange) {
        super.visitWhenConditionInRange(condition)
        if (CONTAINS !in functionNames) return
        if (!condition.operationReference.isStandardContains()) return
        checkLookup(condition, condition.rangeExpression, "in")
    }

    private fun checkLookup(lookup: PsiElement, receiver: KtExpression?, description: String) {
        val reference = receiver as? KtNameReferenceExpression ?: return
        val target = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? VariableDescriptor ?: return
        val type = bindingContext.getType(reference) ?: return
        if (!type.makeNotNullable().isLinearCollection()) return

        val scope = enclosingLoopScope(lookup) ?: return
        val declaration = DescriptorToSourceUtils.descriptorToDeclaration(target)
        // Without source, only a property can be known to live outside the loop (an implicit `it` has none).
        if (declaration == null && target !is PropertyDescriptor) return
        if (declaration != null && PsiTreeUtil.isAncestor(scope, declaration, false)) return
        if (declaration.isSmallLiteral()) return
        if (target.isVar && scope.isAssigned(target)) return

        val message = LINEAR_LOOKUP_IN_LOOP.format(description, reference.getReferencedName())
        report(CodeSmell(issue, Entity.from(lookup), message.withRuleGuide("AG011")))
    }

    private fun KtCallExpression.isKotlinCall(): Boolean =
        getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()?.startsWith("kotlin.") == true

    private fun KtExpression.isStandardContains(): Boolean {
        val name = getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() ?: return false
        return name.startsWith("kotlin.collections.") || name in STANDARD_CONTAINS
    }

    private fun KotlinType.isLinearCollection(): Boolean {
        val names = (listOf(this) + supertypes()).mapNotNull { it.constructor.declarationDescriptor?.fqNameSafe?.asString() }
        return names.none { it in HASHED_TYPES } && names.any { it in LINEAR_TYPES }
    }

    private fun PsiElement?.isSmallLiteral(): Boolean {
        val call = (this as? KtProperty)?.initializer as? KtCallExpression ?: return false
        return call.calleeExpression?.text in LITERAL_FUNCTIONS &&
            call.valueArguments.size <= MAX_LITERAL_SIZE &&
            call.valueArguments.none { it.getSpreadElement() != null }
    }

    private fun PsiElement.isAssigned(target: VariableDescriptor): Boolean =
        anyDescendantOfType<KtBinaryExpression> {
            it.operationToken in KtTokens.ALL_ASSIGNMENTS &&
                (it.left as? KtNameReferenceExpression)?.let { left ->
                    bindingContext[BindingContext.REFERENCE_TARGET, left]
                } == target
        }

    /** The nearest loop body or loop lambda around [lookup], stopping at function and class boundaries. */
    private fun enclosingLoopScope(lookup: PsiElement): PsiElement? {
        var parent = lookup.parent
        while (parent != null && parent !is KtFile) {
            when (parent) {
                is KtNamedFunction, is KtClassOrObject -> return null
                is KtLoopExpression -> if (parent.body?.let { PsiTreeUtil.isAncestor(it, lookup, false) } == true) {
                    return parent
                }
                is KtLambdaExpression -> if (parent.isLoopLambda()) return parent
            }
            parent = parent.parent
        }
        return null
    }

    private fun KtLambdaExpression.isLoopLambda(): Boolean {
        val argument = (parent as? KtLabeledExpression)?.parent ?: parent
        if (argument !is KtValueArgument) return false
        val call = (argument.parent as? KtValueArgumentList)?.parent ?: argument.parent
        if (call !is KtCallExpression || call.calleeExpression?.text !in LOOP_FUNCTIONS) return false
        val callee = call.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() ?: return false
        return callee.startsWith("kotlin.") || callee.startsWith("java.")
    }

    private companion object {
        const val CONTAINS = "contains"
        const val MAX_LITERAL_SIZE = 8
        val LOOP_FUNCTIONS = setOf("forEach", "map", "mapNotNull", "filter", "flatMap", "any", "all")
        val LITERAL_FUNCTIONS = setOf(
            "listOf", "setOf", "arrayOf", "mutableListOf", "intArrayOf", "longArrayOf", "charArrayOf",
        )
        val STANDARD_CONTAINS = setOf(
            "kotlin.sequences.contains", "java.util.Collection.contains", "java.util.List.contains",
            "java.util.ArrayList.contains",
        )
        val HASHED_TYPES = setOf("kotlin.collections.Set", "kotlin.collections.Map")
        val LINEAR_TYPES = setOf(
            "kotlin.collections.Iterable", "kotlin.sequences.Sequence", "kotlin.Array", "kotlin.ByteArray",
            "kotlin.ShortArray", "kotlin.IntArray", "kotlin.LongArray", "kotlin.FloatArray", "kotlin.DoubleArray",
            "kotlin.BooleanArray", "kotlin.CharArray",
        )
    }
}
