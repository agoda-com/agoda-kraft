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
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtDoWhileExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenConditionInRange
import org.jetbrains.kotlin.psi.KtWhenConditionWithExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.KtWhileExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import java.util.Locale

private const val SPOOFABLE_HEADER =
    "'%s' is read inside '%s' and used to choose a trusted caller or to skip a check, so a client can spoof that header and pass the decision. Use the socket address, or pass the header through a helper listed in trustedHeaderHelpers."

/**
 * Reports a spoofable request header used as proof of a trusted caller or as a reason to skip a check.
 *
 * Syntax-only: header names are string literals and function names are prefixes. It does not resolve types.
 */
class SpoofableRequestHeaders(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "Reading a client-supplied header such as X-Forwarded-For to decide that a caller is trusted lets that client spoof the decision. Use the socket address, or a helper listed in trustedHeaderHelpers.".withRuleGuide("AG023"),
        Debt.FIVE_MINS,
    )

    @Configuration("Header names a client can spoof, comma-separated, compared case-insensitively.")
    private val headerNames: String by config(DEFAULT_HEADER_NAMES)

    @Configuration("Function-name prefixes, comma-separated, compared case-insensitively. 'isInternal' matches 'isInternalIp'.")
    private val decisionFunctionNames: String by config(DEFAULT_DECISION_FUNCTIONS)

    @Configuration("Helpers allowed to interpret these headers. A decision that only uses their result is not reported.")
    private val trustedHeaderHelpers: String by config("")

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)
        val name = function.name ?: return
        if (!name.matchesDecisionPrefix()) return
        val headers = headerNameSet()
        if (headers.isEmpty()) return

        val properties = function.localProperties()
        val taint = properties.taintedBy(headers)
        val reported = linkedSetOf<KtExpression>()
        for (decision in function.decisionExpressions()) {
            reported += decision.unshieldedHeaderReads(headers)
            for (reference in decision.simpleNameReferences()) {
                if (reference.isShieldedByTrustedHelper(decision)) continue
                reported += properties.taintOf(reference.getReferencedName(), taint)
            }
        }
        for (read in reported) {
            val header = read.matchedHeaderText(headers) ?: continue
            val message = SPOOFABLE_HEADER.format(header, name)
            report(CodeSmell(issue, Entity.from(read), message.withRuleGuide("AG023")))
        }
    }

    private fun String.matchesDecisionPrefix(): Boolean =
        commaSeparated(decisionFunctionNames).any { prefix -> startsWith(prefix, ignoreCase = true) }

    private fun headerNameSet(): Set<String> =
        commaSeparated(headerNames).map { it.lowercase(Locale.ROOT) }.toSet()

    private fun trustedHelperNames(): Set<String> = commaSeparated(trustedHeaderHelpers).toSet()

    /**
     * Locals whose initializer still carries a spoofable header. A trusted helper around that header
     * produces a clean result, so the local is not tainted. Copies of a tainted local are tainted too.
     * Names are matched as text: a later `var` assignment does not clear the name, and shadowing is not resolved.
     */
    private fun List<KtProperty>.taintedBy(headers: Set<String>): Map<KtProperty, Set<KtExpression>> {
        val taint = mutableMapOf<KtProperty, Set<KtExpression>>()
        var changed = true
        while (changed) {
            changed = false
            for (property in this) {
                val initializer = property.initializer ?: continue
                val sources = initializer.unshieldedSources(this, taint, headers, exclude = property)
                if (sources.isNotEmpty() && sources != taint[property]) {
                    taint[property] = sources
                    changed = true
                }
            }
        }
        return taint
    }

    private fun List<KtProperty>.taintOf(name: String, taint: Map<KtProperty, Set<KtExpression>>): Set<KtExpression> =
        filter { it.name == name }.flatMap { taint[it].orEmpty() }.toSet()

    private fun KtExpression.unshieldedSources(
        properties: List<KtProperty>,
        taint: Map<KtProperty, Set<KtExpression>>,
        headers: Set<String>,
        exclude: KtProperty?,
    ): Set<KtExpression> {
        val reads = unshieldedHeaderReads(headers)
        val copied = simpleNameReferences()
            .filter { !it.isShieldedByTrustedHelper(this) }
            .flatMap { reference ->
                properties.filter { it != exclude && it.name == reference.getReferencedName() }
                    .flatMap { taint[it].orEmpty() }
            }
        return (reads + copied).toSet()
    }

    private fun KtExpression.unshieldedHeaderReads(headers: Set<String>): Set<KtExpression> =
        headerReads(headers).filter { !it.isShieldedByTrustedHelper(this) }.toSet()

    private fun KtExpression.headerReads(headers: Set<String>): List<KtExpression> {
        val reads = mutableListOf<KtExpression>()
        if (this is KtArrayAccessExpression && isSpoofableArrayAccess(headers)) reads += this
        if (this is KtCallExpression && isSpoofableHeaderCall(headers)) reads += this
        reads += collectDescendantsOfType<KtArrayAccessExpression>().filter {
            it.sharesFunctionWith(this) && it.isSpoofableArrayAccess(headers)
        }
        reads += collectDescendantsOfType<KtCallExpression>().filter {
            it.sharesFunctionWith(this) && it.isSpoofableHeaderCall(headers)
        }
        return reads
    }

    private fun KtArrayAccessExpression.isSpoofableArrayAccess(headers: Set<String>): Boolean =
        indexExpressions.any { it.literalText()?.lowercase(Locale.ROOT) in headers }

    private fun KtCallExpression.isSpoofableHeaderCall(headers: Set<String>): Boolean {
        if (simpleCalleeName() !in HEADER_ACCESSORS) return false
        return valueArguments.any { it.getArgumentExpression()?.literalText()?.lowercase(Locale.ROOT) in headers }
    }

    private fun KtExpression.matchedHeaderText(headers: Set<String>): String? {
        val candidates = when (this) {
            is KtArrayAccessExpression -> indexExpressions
            is KtCallExpression -> valueArguments.mapNotNull { it.getArgumentExpression() }
            else -> emptyList()
        }
        return candidates.mapNotNull { it.literalText() }.firstOrNull { it.lowercase(Locale.ROOT) in headers }
    }

    /**
     * An expression-bodied function returns its body. Inside a block, only `if` / `when` / `while` conditions
     * and `return` expressions decide. `do`/`while` is included. A `?: return` is not, unless the header
     * sits in the returned expression or in one of those conditions.
     */
    private fun KtNamedFunction.decisionExpressions(): List<KtExpression> {
        val decisions = mutableListOf<KtExpression>()
        val body = bodyExpression
        if (body != null && body !is KtBlockExpression) decisions += body
        for (conditional in collectHere<KtIfExpression>()) {
            conditional.condition?.let { decisions += it }
        }
        for (whenExpression in collectHere<KtWhenExpression>()) {
            whenExpression.subjectExpression?.let { decisions += it }
            for (entry in whenExpression.entries) {
                for (condition in entry.conditions) {
                    when (condition) {
                        is KtWhenConditionWithExpression -> condition.expression?.let { decisions += it }
                        is KtWhenConditionInRange -> condition.rangeExpression?.let { decisions += it }
                    }
                }
            }
        }
        for (loop in collectHere<KtWhileExpression>()) {
            loop.condition?.let { decisions += it }
        }
        for (loop in collectHere<KtDoWhileExpression>()) {
            loop.condition?.let { decisions += it }
        }
        for (returnExpression in collectHere<KtReturnExpression>()) {
            returnExpression.returnedExpression?.let { decisions += it }
        }
        return decisions
    }

    private fun KtNamedFunction.localProperties(): List<KtProperty> =
        collectHere<KtProperty>().filter { it.isLocal && it.name != null && it.initializer != null }

    private inline fun <reified T : PsiElement> KtNamedFunction.collectHere(): List<T> =
        collectDescendantsOfType<T>().filter { it.getParentOfType<KtNamedFunction>(true) == this }

    private fun KtExpression.simpleNameReferences(): List<KtNameReferenceExpression> {
        val references = collectDescendantsOfType<KtNameReferenceExpression>().toMutableList()
        if (this is KtNameReferenceExpression) references += this
        return references.filter { it.sharesFunctionWith(this) && it.isSimpleVariableRead() }
    }

    private fun KtNameReferenceExpression.isSimpleVariableRead(): Boolean {
        val owner = parent
        if (owner is KtQualifiedExpression && owner.selectorExpression == this) return false
        if (owner is KtCallExpression && owner.calleeExpression == this) return false
        if (owner is KtCallableReferenceExpression) return false
        return true
    }

    /** True when this element is a value argument of a trusted helper inside [boundary], not the call's receiver. */
    private fun PsiElement.isShieldedByTrustedHelper(boundary: PsiElement): Boolean {
        val helpers = trustedHelperNames()
        if (helpers.isEmpty()) return false
        var current = parent
        while (current != null) {
            if (current is KtCallExpression &&
                current.simpleCalleeName() in helpers &&
                current.containsAsArgument(this)
            ) {
                return true
            }
            if (current == boundary) return false
            current = current.parent
        }
        return false
    }

    private fun KtCallExpression.containsAsArgument(element: PsiElement): Boolean {
        if (!PsiTreeUtil.isAncestor(this, element, true)) return false
        val callee = calleeExpression ?: return true
        return !PsiTreeUtil.isAncestor(callee, element, false)
    }

    private fun KtCallExpression.simpleCalleeName(): String? =
        (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

    private fun KtExpression.literalText(): String? {
        val template = unwrapParentheses() as? KtStringTemplateExpression ?: return null
        if (template.entries.any { it !is KtLiteralStringTemplateEntry }) return null
        return template.entries.joinToString(separator = "") { it.text }
    }

    private fun KtExpression.unwrapParentheses(): KtExpression {
        var current = this
        while (current is KtParenthesizedExpression) current = current.expression ?: return current
        return current
    }

    private fun PsiElement.sharesFunctionWith(boundary: PsiElement): Boolean =
        getParentOfType<KtNamedFunction>(false) == boundary.getParentOfType<KtNamedFunction>(false)

    private companion object {
        const val DEFAULT_HEADER_NAMES = "x-forwarded-for,x-forwarded-host,x-real-ip,host"
        const val DEFAULT_DECISION_FUNCTIONS = "isInternal,isTrusted,shouldSkip"
        val HEADER_ACCESSORS = setOf("get", "getHeader", "header", "headers")

        fun commaSeparated(value: String): List<String> =
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
