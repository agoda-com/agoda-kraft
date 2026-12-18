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
import org.jetbrains.kotlin.descriptors.VariableDescriptor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe

private const val TIMING_ADVICE = "This comparison can leak information about the secret through timing. Compare the expected and supplied bytes with MessageDigest.isEqual."
private const val IDENTITY_ADVICE = "This compares whether both variables point to the same array, not whether the bytes match. Use MessageDigest.isEqual to compare the secret bytes."

@RequiresTypeResolution
class ConstantTimeSecretComparison(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        TIMING_ADVICE.withRuleGuide("AG022"),
        Debt.FIVE_MINS,
    )

    @Configuration("Comma-separated whole name parts that identify secrets.")
    private val secretNameParts: Set<String> by config("hash,mac,signature,token,secret,apikey") {
        it.split(',').map { part -> part.trim().lowercase() }.filter { part -> part.isNotEmpty() }.toSet()
    }

    private enum class Kind { VALUE, IDENTITY }
    private data class Comparison(val kind: Kind, val left: KtExpression, val right: KtExpression)

    override fun visitBinaryExpression(expression: KtBinaryExpression) {
        super.visitBinaryExpression(expression)
        val kind = when (expression.operationToken) {
            KtTokens.EQEQ, KtTokens.EXCLEQ -> {
                if (expression.left?.typeName() == BYTE_ARRAY) Kind.IDENTITY else Kind.VALUE
            }
            KtTokens.IDENTIFIER -> {
                val name = expression.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString()
                if (name !in CONTENT_EQUALS_METHODS) return
                Kind.VALUE
            }
            else -> return
        }
        val left = expression.left ?: return
        val right = expression.right ?: return
        inspect(expression, Comparison(kind, left, right))
    }

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val resolved = expression.getResolvedCall(bindingContext) ?: return
        val name = resolved.resultingDescriptor.fqNameSafe.asString()
        if (name != "java.util.Arrays.equals" && name !in EQUALS_METHODS && name !in CONTENT_EQUALS_METHODS) return
        val arguments = resolved.valueArgumentsByIndex ?: return
        fun argument(index: Int) = arguments.getOrNull(index)?.arguments?.singleOrNull()?.getArgumentExpression()
        val first = argument(0) ?: return
        if (name == "java.util.Arrays.equals") {
            val secondIndex = when (arguments.size) {
                2 -> 1
                6 -> 3
                else -> return
            }
            val second = argument(secondIndex) ?: return
            inspect(expression, Comparison(Kind.VALUE, first, second))
            return
        }
        val qualified = expression.parent as? KtQualifiedExpression ?: return
        if (qualified.selectorExpression != expression) return
        val receiver = qualified.receiverExpression
        val kind = if (name in EQUALS_METHODS && receiver.typeName() == BYTE_ARRAY) Kind.IDENTITY else Kind.VALUE
        inspect(expression, Comparison(kind, receiver, first))
    }

    private fun inspect(expression: KtExpression, comparison: Comparison) {
        val leftType = comparison.left.typeName()
        val rightType = comparison.right.typeName()
        if (leftType != rightType || leftType !in COMPARABLE_TYPES) return
        if (!comparison.left.isSecret(mutableSetOf()) && !comparison.right.isSecret(mutableSetOf())) return
        val advice = if (comparison.kind == Kind.IDENTITY) IDENTITY_ADVICE else TIMING_ADVICE
        report(CodeSmell(issue, Entity.from(expression), advice.withRuleGuide("AG022")))
    }

    private fun KtExpression.typeName(): String? =
        bindingContext.getType(this)?.constructor?.declarationDescriptor?.fqNameSafe?.asString()

    private fun KtExpression.isSecret(visited: MutableSet<VariableDescriptor>): Boolean {
        val value = KtPsiUtil.deparenthesize(this) ?: return false
        if (value is KtQualifiedExpression) {
            val call = value.selectorExpression as? KtCallExpression
            if (call?.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() in DIGEST_METHODS &&
                value.typeName() == BYTE_ARRAY
            ) return true
            return value.selectorExpression?.isSecret(visited) == true
        }
        if (value is KtCallExpression) {
            return value.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe?.asString() in DIGEST_METHODS &&
                value.typeName() == BYTE_ARRAY
        }
        val reference = value as? KtNameReferenceExpression ?: return false
        val target = bindingContext[BindingContext.REFERENCE_TARGET, reference] as? VariableDescriptor ?: return false
        if (target.name.asString().hasSecretPart()) return true
        if (target.isVar || !visited.add(target)) return false
        val property = DescriptorToSourceUtils.descriptorToDeclaration(target) as? KtProperty ?: return false
        return property.initializer?.isSecret(visited) == true
    }

    private fun String.hasSecretPart(): Boolean {
        if (lowercase() in secretNameParts) return true
        val words = NAME_BOUNDARY.split(this)
        var previous = ""
        for (word in words) {
            val part = word.lowercase()
            if (part in secretNameParts || previous.isNotEmpty() && previous + part in secretNameParts) return true
            previous = part
        }
        return false
    }

    private companion object {
        const val BYTE_ARRAY = "kotlin.ByteArray"
        val COMPARABLE_TYPES = setOf("kotlin.String", BYTE_ARRAY)
        val NAME_BOUNDARY = Regex("[^A-Za-z0-9]+|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
        val CONTENT_EQUALS_METHODS = setOf("kotlin.collections.contentEquals", "kotlin.text.contentEquals")
        val EQUALS_METHODS = setOf(
            "kotlin.Any.equals", "kotlin.ByteArray.equals", "kotlin.String.equals", "java.lang.String.equals",
            "java.lang.String.equalsIgnoreCase", "kotlin.text.equals", "kotlin.text.equalsIgnoreCase",
        )
        val DIGEST_METHODS = setOf("javax.crypto.Mac.doFinal", "java.security.MessageDigest.digest")
    }
}
