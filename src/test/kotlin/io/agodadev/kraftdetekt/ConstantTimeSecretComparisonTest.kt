package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConstantTimeSecretComparisonTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports secret string comparisons`() {
        val findings = lint("""
            fun compare(secretToken: String, provided: String, apiKey: String) {
                secretToken == provided
                provided != secretToken
                secretToken.equals(provided)
                secretToken.equals(provided, ignoreCase = true)
                apiKey == provided
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 3, 4, 5, 6)
        assertThat(findings.map { it.message }).allMatch {
            it.contains("This comparison can leak information about the secret through timing. Compare the expected and supplied bytes with MessageDigest.isEqual.")
        }
    }

    @Test
    fun `distinguishes byte array identity from content comparisons`() {
        val findings = lint("""
            import java.util.Arrays
            import java.util.Arrays.equals as arraysEqual
            fun compare(signature: ByteArray, provided: ByteArray) {
                signature == provided
                signature != provided
                signature.equals(provided)
                signature.contentEquals(provided)
                signature contentEquals provided
                Arrays.equals(signature, provided)
                arraysEqual(signature, 0, 1, provided, 0, 1)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7, 8, 9, 10)
        assertThat(findings.take(3).map { it.message }).allMatch {
            it.contains("This compares whether both variables point to the same array, not whether the bytes match. Use MessageDigest.isEqual to compare the secret bytes.")
        }
        assertThat(findings.drop(3).map { it.message }).allMatch {
            it.contains("This comparison can leak information about the secret through timing. Compare the expected and supplied bytes with MessageDigest.isEqual.")
        }
    }

    @Test
    fun `recognizes digest results and immutable aliases`() {
        val findings = lint("""
            import java.security.MessageDigest
            import javax.crypto.Mac
            fun compare(digest: MessageDigest, macEngine: Mac, input: ByteArray, provided: ByteArray) {
                digest.digest(input).contentEquals(provided)
                val computed = macEngine.doFinal(input)
                val alias = computed
                alias.contentEquals(provided)
                val other = digest.digest(input)
                java.util.Arrays.equals(other, provided)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 7, 9)
    }

    @Test
    fun `accepts safe comparisons null checks and unrelated names or overloads`() {
        val findings = lint("""
            import java.security.MessageDigest
            import java.util.Arrays
            class TokenBox { fun equals(other: String, extra: Int) = true }
            fun compare(secret: String?, signature: ByteArray, provided: ByteArray, cacheKey: String,
                        etag: String, tokenizer: String, machine: String, box: TokenBox,
                        tokenCount: Int, signatureLength: Int) {
                secret == null
                null != secret
                MessageDigest.isEqual(signature, provided)
                cacheKey == etag
                tokenizer == machine
                tokenCount == signatureLength
                box.equals("x", 1)
                Arrays.equals(intArrayOf(1), intArrayOf(1))
            }
        """)
        assertThat(findings).isEmpty()
    }

    @Test
    fun `uses configured whole name parts`() {
        val code = """
            fun compare(passwordValue: String, passwordless: String, token: String, other: String) {
                passwordValue == other
                passwordless == other
                token == other
            }
        """
        val findings = lint(code, TestConfig("secretNameParts" to "password"))
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2)
    }

    private fun lint(code: String, config: Config = Config.empty) =
        ConstantTimeSecretComparison(config).compileAndLintWithContext(environment, code.trimIndent())
}
