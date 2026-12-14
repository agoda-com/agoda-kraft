package io.agodadev.kraftdetekt

import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private val LOOP_FUNCTIONS = setOf("forEach", "map", "mapNotNull", "filter", "flatMap", "any", "all")

/** Yields the nearest loop first and stops at function and class boundaries. */
internal fun enclosingLoopScopes(expression: PsiElement, context: BindingContext): Sequence<PsiElement> = sequence {
    var parent = expression.parent
    while (parent != null && parent !is KtFile) {
        when (parent) {
            is KtNamedFunction, is KtClassOrObject -> return@sequence
            is KtLoopExpression -> if (parent.body?.let { PsiTreeUtil.isAncestor(it, expression, false) } == true) {
                yield(parent)
            }
            is KtLambdaExpression -> if (parent.isLoopLambda(context)) yield(parent)
        }
        parent = parent.parent
    }
}

private fun KtLambdaExpression.isLoopLambda(context: BindingContext): Boolean {
    val argument = (parent as? KtLabeledExpression)?.parent ?: parent
    if (argument !is KtValueArgument) return false
    val call = (argument.parent as? KtValueArgumentList)?.parent ?: argument.parent
    if (call !is KtCallExpression || call.calleeExpression?.text !in LOOP_FUNCTIONS) return false
    val callee = call.getResolvedCall(context)?.resultingDescriptor?.fqNameSafe?.asString() ?: return false
    return callee.startsWith("kotlin.") || callee.startsWith("java.")
}
