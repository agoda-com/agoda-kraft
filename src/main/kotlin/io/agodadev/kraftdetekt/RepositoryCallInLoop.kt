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
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtLoopExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable
import org.jetbrains.kotlin.types.typeUtil.supertypes

private const val REPOSITORY_CALL_IN_LOOP = "Call to '%s' on '%s' uses a loop value and can trigger a separate database or network round trip per item. Use a batch call for the collection if the API supports it."

@RequiresTypeResolution
class RepositoryCallInLoop(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Performance,
        "AG012: This rule detects calls inside loops on configured repository or client types that use a value from the loop. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG012.md",
        Debt.FIVE_MINS,
    )

    @Configuration(
        "Regular expressions matched against the fully qualified or simple name of the receiver's class. " +
            "An empty list checks nothing.",
    )
    private val typePatterns: List<String> by config(listOf(".*Repository", ".*Dao", ".*Client", ".*Gateway"))

    private val patterns: List<Regex> by lazy {
        typePatterns.map { pattern ->
            try {
                Regex(pattern)
            } catch (error: java.util.regex.PatternSyntaxException) {
                throw IllegalArgumentException("RepositoryCallInLoop: invalid regex in 'typePatterns': $pattern", error)
            }
        }
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (patterns.isEmpty() || expression.valueArguments.isEmpty()) return
        val qualified = expression.parent as? KtQualifiedExpression ?: return
        if (qualified.selectorExpression != expression) return

        val receiverType = bindingContext.getType(qualified.receiverExpression)?.makeNotNullable() ?: return
        val typeName = receiverType.constructor.declarationDescriptor ?: return
        if (receiverType.isExcluded() || !typeName.matchesPattern()) return

        val scopes = enclosingLoopScopes(expression)
        if (scopes.isEmpty()) return
        val loopVariables = loopVariables(scopes)
        if (loopVariables.isEmpty()) return
        if (expression.valueArguments.none { it.getArgumentExpression()?.references(loopVariables) == true }) return

        val callee = expression.calleeExpression?.text ?: return
        val message = REPOSITORY_CALL_IN_LOOP.format(callee, typeName.name.asString())
        report(CodeSmell(issue, Entity.from(qualified), message.withRuleGuide("AG012")))
    }

    private fun DeclarationDescriptor.matchesPattern(): Boolean {
        val qualifiedName = fqNameSafe.asString()
        val simpleName = name.asString()
        return patterns.any { it.matches(qualifiedName) || it.matches(simpleName) }
    }

    private fun KotlinType.isExcluded(): Boolean =
        (listOf(this) + supertypes()).any { it.constructor.declarationDescriptor?.fqNameSafe?.asString() in EXCLUDED_TYPES }

    private fun KtExpression.references(variables: Set<DeclarationDescriptor>): Boolean {
        val references = collectDescendantsOfType<KtNameReferenceExpression>() +
            listOfNotNull(this as? KtNameReferenceExpression)
        return references.any { bindingContext[BindingContext.REFERENCE_TARGET, it] in variables }
    }

    /** Loop variables of every enclosing loop, plus local values computed from them inside the outermost loop. */
    private fun loopVariables(scopes: List<PsiElement>): Set<DeclarationDescriptor> {
        val variables = scopes.flatMapTo(mutableSetOf<DeclarationDescriptor>()) { it.declaredLoopVariables() }
        val derived = scopes.last().collectDescendantsOfType<KtProperty>().filter { it.isLocal && it.initializer != null }
        var changed = true
        while (changed) {
            changed = false
            for (property in derived) {
                val descriptor = bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, property] ?: continue
                if (descriptor !in variables && property.initializer?.references(variables) == true) {
                    variables += descriptor
                    changed = true
                }
            }
        }
        return variables
    }

    private fun PsiElement.declaredLoopVariables(): List<DeclarationDescriptor> {
        val parameters = when (this) {
            is KtForExpression -> listOfNotNull(loopParameter)
            is KtLambdaExpression -> functionLiteral.valueParameters
            else -> emptyList()
        }
        val descriptors = parameters.flatMap { parameter ->
            listOfNotNull(bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, parameter]) +
                parameter.destructuring().mapNotNull { bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, it] }
        }
        val destructured = (this as? KtForExpression)?.destructuringDeclaration?.entries.orEmpty()
            .mapNotNull { bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, it] }
        // The implicit `it` of a lambda has no declaration; it is a parameter of the function descriptor.
        val implicit = (this as? KtLambdaExpression)?.let { bindingContext[BindingContext.FUNCTION, it.functionLiteral] }
            ?.valueParameters.orEmpty()
        return descriptors + destructured + implicit
    }

    private fun KtParameter.destructuring() = destructuringDeclaration?.entries.orEmpty()

    /** Enclosing loops from the nearest outwards, stopping at function and class boundaries. */
    private fun enclosingLoopScopes(call: PsiElement): List<PsiElement> {
        val scopes = mutableListOf<PsiElement>()
        var parent = call.parent
        while (parent != null && parent !is KtFile) {
            when (parent) {
                is KtNamedFunction, is KtClassOrObject -> return scopes
                is KtLoopExpression -> if (parent.body?.let { PsiTreeUtil.isAncestor(it, call, false) } == true) {
                    scopes += parent
                }
                is KtLambdaExpression -> if (parent.isLoopLambda()) scopes += parent
            }
            parent = parent.parent
        }
        return scopes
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
        val LOOP_FUNCTIONS = setOf("forEach", "map", "mapNotNull", "filter", "flatMap", "any", "all")
        val EXCLUDED_TYPES = setOf(
            "kotlin.Result", "kotlin.collections.Iterable", "kotlin.collections.Map", "kotlin.sequences.Sequence",
            "kotlin.Array",
        )
    }
}
