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
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateEntryWithExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.calls.model.ResolvedCall
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.typeUtil.makeNotNullable
import org.jetbrains.kotlin.types.typeUtil.supertypes
import java.util.Locale

private const val SECRET_IN_LOG = "This call can write a secret or a whole request to the log, so credentials or request data can leak into log storage. Log one non-sensitive field, or a method listed in safeProjectionMethods."

private const val DEFAULT_SENSITIVE_NAME_PARTS =
    "token,password,secret,apikey,connectionstring,cookie,authorization"

@RequiresTypeResolution
class SecretsInLogs(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Warning,
        "Logging a secret or a whole request can leak credentials into log storage. Log a single non-sensitive field or a safe projection.".withRuleGuide("AG021"),
        Debt.FIVE_MINS,
    )

    @Configuration(
        "Comma-separated identifier parts treated as secrets. Matched as whole words, case-insensitively, without splitting camel case.",
    )
    private val sensitiveNameParts: String by config(DEFAULT_SENSITIVE_NAME_PARTS)

    @Configuration("Comma-separated method names that are safe to log. Matched case-insensitively. Empty allows nothing.")
    private val safeProjectionMethods: String by config("")

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val resolved = expression.getResolvedCall(bindingContext) ?: return
        val sink = resolved.logSink() ?: return
        val parts = sensitiveNameParts.toConfigSet()
        val safeMethods = safeProjectionMethods.toConfigSet()
        if (resolved.loggedExpressions(sink).none { it.writesSensitive(parts, safeMethods) }) return
        report(CodeSmell(issue, Entity.from(expression), SECRET_IN_LOG.withRuleGuide("AG021")))
    }

    private fun ResolvedCall<*>.logSink(): LogSink? {
        val name = resultingDescriptor.name.asString()
        val qualifiedName = resultingDescriptor.fqNameSafe.asString()
        val owner = qualifiedName.substringBeforeLast('.', "")
        if (owner == "org.slf4j.MDC" && name in MDC_WRITES) return LogSink.CONTEXT
        if (qualifiedName == "mu.withLoggingContext") return LogSink.CONTEXT
        if (name !in LOG_LEVELS) return null
        if (owner == "mu.KotlinLogging") return LogSink.MESSAGE
        val receiver = dispatchReceiver?.type ?: extensionReceiver?.type ?: return null
        return if (receiver.isLoggerType()) LogSink.MESSAGE else null
    }

    private fun ResolvedCall<*>.loggedExpressions(sink: LogSink): List<KtExpression> {
        val expressions = mutableListOf<KtExpression>()
        for ((parameter, arguments) in valueArguments) {
            val parameterName = parameter.name.asString()
            if (sink == LogSink.CONTEXT && parameterName in CONTEXT_PARAMETERS_TO_SKIP) continue
            for (argument in arguments.arguments) {
                val value = argument.getArgumentExpression() ?: continue
                // The withLoggingContext body is the code to run, not an MDC entry.
                if (sink == LogSink.CONTEXT && value.unwrap() is KtLambdaExpression) continue
                expressions += value
            }
        }
        return expressions
    }

    private fun KtExpression.writesSensitive(parts: Set<String>, safeMethods: Set<String>): Boolean {
        val expression = unwrap()
        return when (expression) {
            is KtStringTemplateExpression -> expression.entries.any { entry ->
                entry is KtStringTemplateEntryWithExpression &&
                    entry.expression?.writesSensitive(parts, safeMethods) == true
            }
            is KtLambdaExpression -> expression.resultExpressions().any { it.writesSensitive(parts, safeMethods) }
            is KtReturnExpression -> expression.returnedExpression?.writesSensitive(parts, safeMethods) == true
            is KtIfExpression ->
                expression.then?.writesSensitive(parts, safeMethods) == true ||
                    expression.`else`?.writesSensitive(parts, safeMethods) == true
            is KtWhenExpression -> expression.entries.any { it.expression?.writesSensitive(parts, safeMethods) == true }
            is KtBinaryExpression -> when {
                expression.operationReference.getReferencedName() == "to" ||
                    expression.operationToken == KtTokens.PLUS ->
                    expression.left?.writesSensitive(parts, safeMethods) == true ||
                        expression.right?.writesSensitive(parts, safeMethods) == true
                else -> expression.hasWholeRequestOrCollectionType()
            }
            is KtQualifiedExpression -> {
                val selector = expression.selectorExpression
                when (selector) {
                    is KtCallExpression ->
                        selector.writesSensitiveCall(expression.receiverExpression, parts, safeMethods)
                    null -> expression.hasWholeRequestOrCollectionType()
                    else -> expression.writesSensitiveProperty(selector, parts)
                }
            }
            is KtCallExpression -> expression.writesSensitiveCall(receiver = null, parts, safeMethods)
            is KtNameReferenceExpression ->
                expression.getReferencedName().hasSensitivePart(parts) || expression.hasWholeRequestOrCollectionType()
            is KtDeclaration -> false
            else -> expression.hasWholeRequestOrCollectionType()
        }
    }

    /**
     * A property read logs the property, not the receiver. `request.itemId` is the id;
     * `request` and `request.headers` are the whole value.
     */
    private fun KtQualifiedExpression.writesSensitiveProperty(selector: KtExpression, parts: Set<String>): Boolean {
        val name = (selector as? KtNameReferenceExpression)?.getReferencedName() ?: return hasWholeRequestOrCollectionType()
        return name.hasSensitivePart(parts) ||
            isCollectionAccessor(name, receiverExpression) ||
            hasWholeRequestOrCollectionType()
    }

    private fun KtCallExpression.writesSensitiveCall(
        receiver: KtExpression?,
        parts: Set<String>,
        safeMethods: Set<String>,
    ): Boolean {
        if (isSafeProjection(safeMethods)) return false
        val name = calleeExpression?.text
        if (name != null && name.hasSensitivePart(parts)) return true
        if (name != null && isCollectionAccessor(name, receiver, this)) return true
        if (hasWholeRequestOrCollectionType()) return true
        // A call on a request or a secret can still write that value (`toString()`, `toSafeLog()`).
        if (receiver != null && receiver.writesSensitive(parts, safeMethods)) return true
        return valueArguments.any { argument ->
            val value = argument.getArgumentExpression() ?: return@any false
            value.unwrap() !is KtLambdaExpression && value.writesSensitive(parts, safeMethods)
        }
    }

    private fun KtCallExpression.isSafeProjection(safeMethods: Set<String>): Boolean {
        val name = calleeExpression?.text ?: return false
        return name.lowercase(Locale.ROOT) in safeMethods
    }

    private fun KtLambdaExpression.resultExpressions(): List<KtExpression> {
        val body = bodyExpression ?: return emptyList()
        val results = mutableListOf<KtExpression>()
        body.statements.lastOrNull()?.takeUnless { it is KtDeclaration }?.let(results::add)
        val callName = getStrictParentOfType<KtCallExpression>()?.calleeExpression?.text
        body.collectDescendantsOfType<KtReturnExpression>().forEach { returnExpression ->
            val label = returnExpression.getLabelName() ?: return@forEach
            if (callName == null || label == callName) {
                returnExpression.returnedExpression?.let(results::add)
            }
        }
        return results
    }

    private fun isCollectionAccessor(name: String, receiver: KtExpression?, call: KtCallExpression? = null): Boolean {
        if (name.lowercase(Locale.ROOT) !in COLLECTION_ACCESSORS) return false
        val receiverType = when {
            receiver != null -> bindingContext.getType(receiver)
            call != null -> {
                val resolved = call.getResolvedCall(bindingContext)
                resolved?.dispatchReceiver?.type ?: resolved?.extensionReceiver?.type
            }
            else -> null
        } ?: return false
        return receiverType.isWholeMessageType()
    }

    private fun KtExpression.hasWholeRequestOrCollectionType(): Boolean {
        val type = bindingContext.getType(this) ?: return false
        return type.isWholeMessageType() || type.isHeaderCollectionType()
    }

    private fun KotlinType.isLoggerType(): Boolean = hierarchyNames().any { it in LOGGER_TYPES }

    private fun KotlinType.isWholeMessageType(): Boolean = hierarchyNames().any { it in WHOLE_MESSAGE_TYPES }

    private fun KotlinType.isHeaderCollectionType(): Boolean = hierarchyNames().any { it in HEADER_COLLECTION_TYPES }

    private fun KotlinType.hierarchyNames(): Sequence<String> = sequence {
        val seen = mutableSetOf<String>()
        val pending = ArrayDeque<KotlinType>()
        pending.add(makeNotNullable())
        while (pending.isNotEmpty()) {
            val type = pending.removeFirst().makeNotNullable()
            val name = type.constructor.declarationDescriptor?.fqNameSafe?.asString() ?: continue
            if (!seen.add(name)) continue
            yield(name)
            type.supertypes().forEach { pending.add(it) }
        }
    }

    private fun KtExpression.unwrap(): KtExpression {
        var current = this
        while (true) {
            current = KtPsiUtil.deparenthesize(current) ?: return current
            when {
                current is KtPostfixExpression && current.operationToken == KtTokens.EXCLEXCL ->
                    current = current.baseExpression ?: return current
                current is KtBinaryExpressionWithTypeRHS &&
                    current.operationReference.getReferencedName() in setOf("as", "as?") ->
                    current = current.left
                else -> return current
            }
        }
    }

    private enum class LogSink { MESSAGE, CONTEXT }

    private companion object {
        val LOG_LEVELS = setOf("trace", "debug", "info", "warn", "error")
        val MDC_WRITES = setOf("put", "putCloseable", "setContextMap")
        val CONTEXT_PARAMETERS_TO_SKIP = setOf("body", "restorePrevious")
        val LOGGER_TYPES = setOf("org.slf4j.Logger", "mu.KLogger")
        val WHOLE_MESSAGE_TYPES = setOf(
            "io.ktor.server.request.ApplicationRequest",
            "io.ktor.server.response.ApplicationResponse",
            "io.ktor.server.application.ApplicationCall",
            "jakarta.servlet.http.HttpServletRequest",
            "jakarta.servlet.http.HttpServletResponse",
            "javax.servlet.http.HttpServletRequest",
            "javax.servlet.http.HttpServletResponse",
        )
        val HEADER_COLLECTION_TYPES = setOf("io.ktor.http.Headers", "io.ktor.http.Parameters")

        /**
         * `parameterMap` is the Kotlin property for Java's `getParameterMap()`.
         */
        val COLLECTION_ACCESSORS = setOf(
            "headers",
            "cookies",
            "parameters",
            "queryparameters",
            "getheaders",
            "getcookies",
            "getparametermap",
            "parametermap",
        )
    }
}

/**
 * Whole-word, case-insensitive match. A part matches only when it is bounded by the start or end of [this]
 * or by a non-letter. `token` matches `token`, `user_token` and `token_id`. It does not match `tokenCount`
 * or `TokenType`. `apiKey` matches `apikey` because the whole name is that part. Camel case is not split.
 */
private fun String.hasSensitivePart(parts: Set<String>): Boolean {
    if (parts.isEmpty()) return false
    val lower = lowercase(Locale.ROOT)
    return parts.any { part ->
        if (part.isEmpty()) return@any false
        var from = 0
        while (from <= lower.length - part.length) {
            val index = lower.indexOf(part, from)
            if (index < 0) return@any false
            val before = index == 0 || !lower[index - 1].isLetter()
            val end = index + part.length
            val after = end == lower.length || !lower[end].isLetter()
            if (before && after) return@any true
            from = index + 1
        }
        false
    }
}

private fun String.toConfigSet(): Set<String> =
    split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }.toSet()
