package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Severity
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConstantTimeSecretComparisonTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports a string compared with == or !=`() {
        val findings = lint("""
            class Request(val token: String)
            fun check(request: Request, token: String, provided: String): Boolean {
                val same = token == provided
                val different = token != provided
                val property = request.token == provided
                return same || different || property
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(3, 4, 5)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("ConstantTimeSecretComparison")
        assertThat(findings.first().issue.severity).isEqualTo(Severity.Warning)
        assertThat(findings.first().message).isEqualTo(
            "AG022: This comparison of a secret, MAC, or signature stops at the first differing byte, so its duration can reveal the value. Decode hex or Base64 to bytes if needed, then compare with MessageDigest.isEqual. See https://agoda-com.github.io/agoda-kraft/AG022/",
        )
    }

    @Test
    fun `reports ByteArray contentEquals`() {
        val findings = lint("""
            fun check(token: ByteArray, signature: ByteArray, provided: ByteArray): Boolean {
                val dotted = token.contentEquals(provided)
                val infix = signature contentEquals provided
                return dotted || infix
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 3)
    }

    @Test
    fun `reports a MessageDigest digest or Mac doFinal result`() {
        val findings = lint("""
            import java.security.MessageDigest
            import javax.crypto.Mac

            fun check(
                messageDigest: MessageDigest,
                maybe: MessageDigest?,
                mac: Mac,
                payload: ByteArray,
                provided: ByteArray,
            ): Boolean {
                val computed = messageDigest.digest(payload)
                val direct = messageDigest.digest(payload) == provided
                val stored = computed == provided
                val parenthesized = (messageDigest.digest(payload)) == provided
                val safe = maybe?.digest(payload) == provided
                val noArg = messageDigest.digest() == provided
                val macBytes = mac.doFinal(payload) == provided
                val macNoArg = mac.doFinal() == provided
                return direct || stored || parenthesized || safe || noArg || macBytes || macNoArg
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(12, 13, 14, 15, 16, 17, 18)
    }

    @Test
    fun `does not report MessageDigest isEqual`() {
        assertThat(lint("""
            import java.security.MessageDigest
            import java.security.MessageDigest.isEqual

            fun qualified(token: ByteArray, provided: ByteArray) = MessageDigest.isEqual(token, provided)

            fun imported(token: ByteArray, provided: ByteArray) = isEqual(token, provided)

            fun fullyQualified(token: ByteArray, secret: ByteArray) =
                java.security.MessageDigest.isEqual(token, secret)

            fun besideARealFinding(token: ByteArray, provided: ByteArray): Boolean {
                val safe = MessageDigest.isEqual(token, provided)
                val unsafe = token.contentEquals(provided)
                return safe || unsafe
            }
        """).map { it.entity.location.source.line }).containsExactly(13)
    }

    @Test
    fun `does not report a non-secret name such as etag`() {
        assertThat(lint("""
            import java.security.MessageDigest

            fun check(
                etag: String,
                cacheKey: String,
                other: String,
                token: String,
                digest: MessageDigest,
                payload: ByteArray,
            ): Boolean {
                val tagMatch = etag == other
                val tagBytes = etag.contentEquals(other)
                val keyMatch = cacheKey == other
                val literal = "token" == other
                val missing = token == null
                val present = token != null
                val sameRef = token === other
                val differentRef = token !== other
                val codes = other.hashCode() == etag.hashCode()
                val written = digest.digest(payload, 0, payload.size)
                val lengthMatch = written == payload.size
                return tagMatch || tagBytes || keyMatch || literal || missing || present ||
                    sameRef || differentRef || codes || lengthMatch
            }
        """)).isEmpty()
    }

    @Test
    fun `matches a secret part only as a whole word`() {
        val findings = lint("""
            fun check(
                token: String,
                Token: String,
                token2: String,
                user_token: String,
                digital_signature: String,
                apiKey: String,
                APIKEY: String,
                tokenCount: String,
                TokenType: String,
                userToken: String,
                authToken: String,
                api_key: String,
                hmac: String,
                hashCode: String,
                other: String,
            ): Boolean {
                val a = token == other
                val b = Token == other
                val c = token2 == other
                val d = user_token == other
                val e = digital_signature == other
                val f = apiKey == other
                val g = APIKEY == other
                val h = tokenCount == other
                val i = TokenType == other
                val j = userToken == other
                val k = authToken == other
                val l = api_key == other
                val m = hmac == other
                val n = hashCode == other
                return listOf(a, b, c, d, e, f, g, h, i, j, k, l, m, n).any { it }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(18, 19, 20, 21, 22, 23, 24)
    }

    @Test
    fun `reports equals, equalsIgnoreCase, and Arrays equals`() {
        val findings = lint("""
            import java.util.Arrays

            fun check(token: String, secret: ByteArray, provided: String, providedBytes: ByteArray): Boolean {
                val byEquals = provided.equals(token)
                val byIgnoreCase = token.equalsIgnoreCase(provided)
                val byKotlinIgnoreCase = token.equals(provided, ignoreCase = true)
                val byArrays = Arrays.equals(providedBytes, secret)
                val byQualifiedArrays = java.util.Arrays.equals(secret, providedBytes)
                return byEquals || byIgnoreCase || byKotlinIgnoreCase || byArrays || byQualifiedArrays
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7, 8)
    }

    @Test
    fun `reports string value comparisons but not equals calls with null`() {
        val findings = lint("""
            fun compare(token: String, secret: String?, other: String) {
                token.equals(null)
                secret?.equals(null)
                secret.equals(null, ignoreCase = true)
                token.equals(other)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(5)
    }

    @Test
    fun `reads secretNameParts from config and keeps the default under Config empty`() {
        val code = """
            fun check(etag: String, token: String, password: String, other: String): Boolean {
                val a = etag == other
                val b = token == other
                val c = password == other
                return a || b || c
            }
        """
        assertThat(lint(code, Config.empty).map { it.entity.location.source.line }).containsExactly(3)
        assertThat(lint(code, TestConfig("secretNameParts" to "etag")).map { it.entity.location.source.line })
            .containsExactly(2)
        assertThat(lint(code, TestConfig("secretNameParts" to "TOKen")).map { it.entity.location.source.line })
            .containsExactly(3)
        assertThat(lint(code, TestConfig("secretNameParts" to " etag , , password ")).map { it.entity.location.source.line })
            .containsExactly(2, 4)
        assertThat(lint(code, TestConfig("secretNameParts" to ""))).isEmpty()

        val hashed = """
            import java.security.MessageDigest

            fun check(digest: MessageDigest, payload: ByteArray, provided: ByteArray) =
                digest.digest(payload) == provided
        """
        assertThat(lint(hashed, TestConfig("secretNameParts" to ""))).hasSize(1)
    }

    @Test
    fun `does not report a suppressed comparison`() {
        assertThat(lint("""
            @Suppress("ConstantTimeSecretComparison")
            fun check(token: String, provided: String) = token == provided
        """)).isEmpty()
    }

    @Test
    fun `is registered on the agoda-kraft ruleset`() {
        val rules = AgodaKraftDetektExtension().instance(Config.empty).rules
        assertThat(rules.filterIsInstance<ConstantTimeSecretComparison>()).hasSize(1)
    }

    private fun lint(code: String, config: Config = Config.empty) =
        ConstantTimeSecretComparison(config).compileAndLintWithContext(environment, code.trimIndent())
}
