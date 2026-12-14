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
import org.jetbrains.kotlin.com.intellij.psi.PsiComment
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

private const val COMMENTED_OUT_CODE = "This comment looks like disabled Kotlin code, which can drift out of date because it is not compiled or tested. Remove it if obsolete and use version control to recover it if needed."

/**
 * Heuristic detector for commented-out Kotlin code.
 *
 * A run of consecutive `//` comments, or a single non-KDoc block comment, is reported only when its text parses
 * as Kotlin statements, contains at least one line that looks like code, and shows no sign of prose.
 */
class CommentedOutCode(config: Config) : Rule(config) {
    override val issue = Issue(
        javaClass.simpleName,
        Severity.Style,
        "AG017: This rule detects comments that appear to contain disabled Kotlin code. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG017.md",
        Debt.FIVE_MINS,
    )

    @Configuration("Minimum number of non-blank comment lines a comment must have to be reported.")
    private val minLines: Int by config(1)

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val source = file.text
        val comments = file.collectDescendantsOfType<PsiComment>()
            .filter { it.tokenType == KtTokens.EOL_COMMENT || it.tokenType == KtTokens.BLOCK_COMMENT }
            .sortedBy { it.textRange.startOffset }
        val runs = mutableListOf<MutableList<PsiComment>>()
        for (comment in comments) {
            if (comment.tokenType == KtTokens.EOL_COMMENT && !comment.startsItsLine(source)) continue
            val run = runs.lastOrNull()
            if (run != null && comment.continues(run.last(), source)) run += comment else runs += mutableListOf(comment)
        }
        for (run in runs) {
            val lines = run.flatMap { it.contentLines() }.map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < minLines || !isCommentedOutCode(file, lines)) continue
            report(CodeSmell(issue, Entity.from(run.first()), COMMENTED_OUT_CODE.withRuleGuide("AG017")))
        }
    }

    private fun PsiComment.startsItsLine(source: String): Boolean {
        val start = textRange.startOffset
        return source.substring(source.lastIndexOf('\n', start - 1) + 1, start).isBlank()
    }

    private fun PsiComment.continues(previous: PsiComment, source: String): Boolean {
        if (tokenType != KtTokens.EOL_COMMENT || previous.tokenType != KtTokens.EOL_COMMENT) return false
        val gap = source.substring(previous.textRange.endOffset, textRange.startOffset)
        return gap.isBlank() && gap.count { it == '\n' } == 1
    }

    private fun PsiComment.contentLines(): List<String> =
        if (tokenType == KtTokens.EOL_COMMENT) {
            listOf(text.removePrefix("//"))
        } else {
            text.removePrefix("/*").removeSuffix("*/").lines().map { it.trim().removePrefix("*") }
        }

    private fun isCommentedOutCode(file: KtFile, lines: List<String>): Boolean {
        if (lines.any { it.isProse() || marker.containsMatchIn(it) || licenseWords.containsMatchIn(it) }) return false
        if (lines.none { it.looksLikeCode() }) return false
        return parsesAsStatements(file, lines.joinToString("\n"))
    }

    private fun String.isProse(): Boolean {
        if (last() in ".!?:") return true
        if (contains("://") && !contains('"')) return true
        if (separator.matches(this)) return true
        if (sentenceStart.containsMatchIn(this)) return true
        val tokens = split(whitespace)
        val words = tokens.count { word -> alphabetic.matches(word) && word.trim(',', ';') !in keywords }
        val codeTokens = tokens.count { !alphabetic.matches(it) }
        return words >= PROSE_WORD_COUNT && codeTokens <= PROSE_MAX_CODE_TOKENS
    }

    private fun String.looksLikeCode(): Boolean =
        contains('=') || call.containsMatchIn(this) || statementStart.containsMatchIn(this) ||
            endsWith('{') || endsWith('}')

    private fun parsesAsStatements(file: KtFile, text: String): Boolean {
        val parsed = KtPsiFactory(file.project, false).createFile("commented_out.kt", "fun f() {\n$text\n}")
        val function = parsed.declarations.singleOrNull() as? KtNamedFunction ?: return false
        val body = function.bodyBlockExpression ?: return false
        if (body.statements.isEmpty() || parsed.collectDescendantsOfType<PsiErrorElement>().isNotEmpty()) return false
        // Prose often parses as a chain of infix calls such as `increment the counter`.
        return parsed.collectDescendantsOfType<KtBinaryExpression>().none { expression ->
            val operation = expression.operationReference
            operation.getReferencedNameElementType() == KtTokens.IDENTIFIER && operation.getReferencedName() !in infixes
        }
    }

    private companion object {
        const val PROSE_WORD_COUNT = 4
        const val PROSE_MAX_CODE_TOKENS = 2
        val whitespace = Regex("\\s+")
        val alphabetic = Regex("[A-Za-z']+[,;]?")
        val separator = Regex("[-=*#~_/]{3,}")
        val sentenceStart = Regex("^[A-Z][a-z]+ +[A-Za-z]")
        val call = Regex("\\w\\(.*\\)|\\b(if|for|while|when)\\s*\\(")
        val statementStart = Regex("^(return\\b|val |var |fun )")
        val marker = Regex(
            "^(todo|fixme|note|xxx|hack|region|endregion|noinspection|ktlint-disable|ktlint-enable|detekt|nolint|" +
                "language=|@formatter|mark:|see\\b|warning|important)",
            RegexOption.IGNORE_CASE,
        )
        val licenseWords = Regex("copyright|licen[sc]e|spdx", RegexOption.IGNORE_CASE)
        val keywords = setOf(
            "val", "var", "fun", "return", "if", "else", "for", "while", "when", "is", "in", "as", "null", "true",
            "false", "this", "super", "throw", "try", "catch", "finally", "break", "continue", "object", "class",
            "interface", "private", "public", "internal", "protected", "override", "open", "abstract", "final", "const",
            "lateinit", "suspend", "inline", "do", "by", "it",
        )
        val infixes = setOf("to", "until", "downTo", "step", "shl", "shr", "ushr", "and", "or", "xor", "zip")
    }
}
