package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class HardcodedOperationalValueTest {
    private val declarations = """
        class Client(val url: String = "", val timeoutMs: Int = 0, val retries: Int = 0)
        fun connect(url: String, timeoutMs: Int = 0, maxRetries: Int = 0, ttl: Long = 0, name: String = "") {}
    """

    @Test
    fun `reports a url string literal`() {
        val findings = lint("""
            $declarations
            fun run() {
                connect("https://api.example.com/v1/items")
                connect("HTTP://example.org")
            }
        """)

        assertThat(findings).hasSize(2)
        val message = findings.first().message
        assertThat(message)
            .startsWith("AG018: ")
            .endsWith(" see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG018.md")
        assertThat(message.substringBeforeLast(" see "))
            .contains("Read the endpoint from configuration if it needs to vary by deployment.")
            .doesNotContain("api.example.com", "https")
    }

    @Test
    fun `reports url property initializers that are not const`() {
        assertThat(lint("""
            object Defaults {
                val endpoint = "https://api.example.com"
            }
        """)).hasSize(1)
    }

    @Test
    fun `reports integer literals in named arguments with operational names`() {
        val findings = lint("""
            $declarations
            fun run() {
                connect("x", timeoutMs = 5000, maxRetries = 3, ttl = 60_000L)
                Client(retries = 5)
            }
        """.replace("\"x\"", "name"))

        assertThat(findings.map { it.message }).hasSize(4)
        assertThat(findings.first().message)
            .startsWith("AG018: ")
            .contains("timeoutMs", "5000", "Read it from configuration if it needs operational tuning.")
            .endsWith(" see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG018.md")
    }

    @Test
    fun `honors a custom argument name pattern`() {
        val code = """
            fun poll(pollEvery: Int = 0, timeoutMs: Int = 0) {}
            fun run() { poll(pollEvery = 30, timeoutMs = 40) }
        """
        val findings = lint(code, TestConfig("argumentNamePattern" to ".*Every"))
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("pollEvery")
    }

    @Test
    fun `each check can be turned off`() {
        val code = """
            $declarations
            fun run() { connect("https://example.com", timeoutMs = 500) }
        """
        assertThat(lint(code, TestConfig("checkUrls" to false)).map { it.message }).hasSize(1)
        assertThat(lint(code, TestConfig("checkNamedArguments" to false)).map { it.message }).hasSize(1)
        assertThat(lint(code, TestConfig("checkUrls" to false, "checkNamedArguments" to false))).isEmpty()
    }

    @Test
    fun `does not report const vals annotation arguments or allowed hosts`() {
        val config = TestConfig("allowedHosts" to listOf("schemas.example.org"))
        assertThat(lint("""
            annotation class Link(val value: String, val timeoutMs: Int = 0)
            const val ENDPOINT = "https://api.example.com"
            object Constants { const val BASE = "https://api.example.com/v2" }
            @Link("https://docs.example.com", timeoutMs = 500)
            class Documented
            val namespace = "http://schemas.example.org/2001/schema"
            val nested = "https://xml.schemas.example.org/a"
        """, config)).isEmpty()
    }

    @Test
    fun `does not report urls inside sentences templates or non-urls`() {
        assertThat(lint("""
            fun run(host: String) {
                println("See https://example.com for details")
                println("https://${'$'}host/items")
                println("https://")
                println("https://example.com and more")
                println("ftp://example.com/file")
                println("httpsomething")
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report positional arguments other names zero or one or non-literals`() {
        assertThat(lint("""
            $declarations
            const val LIMIT = 5000
            fun run(configured: Int) {
                connect("x", 5000)
                connect("x", timeoutMs = 0, maxRetries = 1)
                connect("x", timeoutMs = LIMIT, maxRetries = configured)
                connect("x", timeoutMs = -1)
                connect(url = "x", name = "retry")
                Client(url = "x")
            }
            class Sized(val size: Int)
            val sized = Sized(size = 5000)
        """.replace("\"x\"", "\"\""))).isEmpty()
    }

    @Test
    fun `does not report suppressed code`() {
        assertThat(lint("""
            @Suppress("HardcodedOperationalValue")
            val endpoint = "https://api.example.com"
        """)).isEmpty()
    }

    @Test
    fun `checks the normalized URI host rather than userinfo or a deceptive suffix`() {
        assertThat(lint("""
            val allowed = "https://user:secret@SCHEMAS.example.org:443/path"
            val subdomain = "https://sub.schemas.example.org/path"
            val deceptive = "https://schemas.example.org.evil.example/path"
            val malformed = "https://schemas.example.org:bad/path"
        """, TestConfig("allowedHosts" to listOf("schemas.example.org"))).map { it.entity.location.source.line })
            .containsExactly(3, 4)
    }

    private fun lint(code: String, config: Config = Config.empty) =
        HardcodedOperationalValue(config).lint(code.trimIndent())
}
