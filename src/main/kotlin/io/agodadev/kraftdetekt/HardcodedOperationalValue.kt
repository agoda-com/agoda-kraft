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
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtLiteralStringTemplateEntry
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

private const val HARDCODED_URL = "This hardcoded URL ties the endpoint to the code. Read it from configuration so deployments can change the endpoint without changing code."
private const val HARDCODED_NAMED_ARGUMENT = "Named argument '%s' hardcodes %s. Read it from configuration so the setting can be tuned without changing code."

/**
 * Reports URL string literals and integer literals passed as operational named arguments (timeouts, retries and
 * similar) so they can move to configuration. Restrict it to production sources with the rule's `excludes`.
 */
class HardcodedOperationalValue(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Maintainability,
        "AG018: This rule detects hardcoded URLs and integer literals in named arguments for settings such as timeouts and retries. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG018.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Report string literals that are a complete http(s) URL.")
    private val checkUrls: Boolean by config(true)

    @Configuration("Report integer literals passed as named arguments whose name matches 'argumentNamePattern'.")
    private val checkNamedArguments: Boolean by config(true)

    @Configuration("URL hosts (and their subdomains) that may be hardcoded.")
    private val allowedHosts: List<String> by config(emptyList<String>())

    @Configuration("Case-insensitive pattern the whole argument name must match for 'checkNamedArguments'.")
    private val argumentNamePattern: Regex by config("(?i).*(timeout|retries|retry|ttl|interval|delay).*") {
        it.toRegex()
    }

    override fun visitStringTemplateExpression(expression: KtStringTemplateExpression) {
        super.visitStringTemplateExpression(expression)
        if (!checkUrls) return
        val entries = expression.entries
        if (entries.isEmpty() || entries.any { it !is KtLiteralStringTemplateEntry }) return
        val text = entries.joinToString("") { it.text }
        if (!url.matches(text) || isAllowedHost(text)) return
        if (expression.getStrictParentOfType<KtAnnotationEntry>() != null) return
        val property = expression.getStrictParentOfType<KtProperty>()
        if (property != null && property.hasModifier(KtTokens.CONST_KEYWORD)) return
        // The literal is deliberately not echoed: URLs can carry credentials or tokens that would reach CI logs and
        // reports. The finding's location identifies the literal.
        report(CodeSmell(issue, Entity.from(expression), HARDCODED_URL.withRuleGuide("AG018")))
    }

    override fun visitArgument(argument: KtValueArgument) {
        super.visitArgument(argument)
        if (!checkNamedArguments) return
        val name = argument.getArgumentName()?.asName?.asString() ?: return
        val literal = argument.getArgumentExpression() as? KtConstantExpression ?: return
        if (literal.node.elementType != KtNodeTypes.INTEGER_CONSTANT) return
        if (!argumentNamePattern.matches(name)) return
        val value = parse(literal.text) ?: return
        if (value == 0L || value == 1L) return
        if (argument.getStrictParentOfType<KtAnnotationEntry>() != null) return
        val message = HARDCODED_NAMED_ARGUMENT.format(name, literal.text)
        report(CodeSmell(issue, Entity.from(literal), message.withRuleGuide("AG018")))
    }

    private fun isAllowedHost(url: String): Boolean {
        val host = try {
            java.net.URI(url).host?.lowercase() ?: return false
        } catch (_: java.net.URISyntaxException) {
            return false
        }
        return allowedHosts.any { allowed ->
            val entry = allowed.trim().lowercase()
            entry.isNotEmpty() && (host == entry || host.endsWith(".$entry"))
        }
    }

    private fun parse(text: String): Long? {
        val digits = text.replace("_", "").trimEnd('L', 'l', 'u', 'U')
        return when {
            digits.startsWith("0x", ignoreCase = true) -> digits.substring(2).toLongOrNull(HEX_RADIX)
            digits.startsWith("0b", ignoreCase = true) -> digits.substring(2).toLongOrNull(BINARY_RADIX)
            else -> digits.toLongOrNull()
        }
    }

    private companion object {
        const val HEX_RADIX = 16
        const val BINARY_RADIX = 2
        val url = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
    }
}
