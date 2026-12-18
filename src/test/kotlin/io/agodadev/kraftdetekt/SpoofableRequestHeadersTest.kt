package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SpoofableRequestHeadersTest {
    @Test
    fun `reports a trust helper that returns X-Forwarded-For`() {
        val findings = lint(
            """
            fun isInternal(headers: Map<String, String>): Boolean {
                return headers["X-Forwarded-For"] == "10.0.0.1"
            }

            fun isInternalIp(headers: Map<String, String>): Boolean {
                val forwarded = headers["X-Forwarded-For"]
                return forwarded?.startsWith("10.") == true
            }
            """,
        )

        assertThat(findings).hasSize(2)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("SpoofableRequestHeaders")
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 6)
        assertThat(findings[0].message)
            .startsWith("AG023: ")
            .contains("'X-Forwarded-For'", "isInternal")
            .endsWith(" See https://agoda-com.github.io/agoda-kraft/AG023/")
        assertThat(findings[1].message).contains("'X-Forwarded-For'", "isInternalIp")
    }

    @Test
    fun `does not report a header that is only logged or stored`() {
        assertThat(
            lint(
                """
                fun isInternal(headers: Map<String, String>) {
                    val forwarded = headers["X-Forwarded-For"]
                    println(forwarded)
                    cache(forwarded)
                }

                fun isTrusted(headers: Map<String, String>) {
                    println(headers["X-Forwarded-For"])
                }
                """,
            ),
        ).isEmpty()
    }

    @Test
    fun `does not report a header passed to an allow-listed helper`() {
        val code = """
            fun isInternal(headers: Map<String, String>): Boolean {
                return clientIp(headers["X-Forwarded-For"])
            }

            fun isInternalIp(headers: Map<String, String>): Boolean {
                val forwarded = headers["X-Forwarded-For"]
                return clientIp(forwarded)
            }
        """
        assertThat(lint(code)).hasSize(2)
        assertThat(lint(code, TestConfig("trustedHeaderHelpers" to "clientIp"))).isEmpty()
    }

    @Test
    fun `does not report a function outside the decision prefixes`() {
        assertThat(
            lint(
                """
                fun describe(headers: Map<String, String>) = headers["X-Forwarded-For"]

                fun isNotInternal(headers: Map<String, String>) = headers["X-Forwarded-For"] == "10.0.0.1"
                """,
            ),
        ).isEmpty()
    }

    @Test
    fun `matches Host case-insensitively`() {
        val findings = lint(
            """
            fun isTrusted(request: Request): Boolean {
                return request.getHeader("HOST") == "internal.example"
            }

            fun IsTrusted(headers: Map<String, String>): Boolean {
                return header("Host") == "internal.example" || headers["hOsT"] != null
            }
            """,
        )

        assertThat(findings).hasSize(3)
        assertThat(findings.map { it.message }).allSatisfy { message ->
            assertThat(message).containsIgnoringCase("host")
        }
    }

    @Test
    fun `does not report a socket address or a remoteIp parameter`() {
        assertThat(
            lint(
                """
                fun isInternal(call: Call) = call.request.local.remoteHost.startsWith("10.")

                fun isTrusted(remoteIp: String) = remoteIp.startsWith("10.")
                """,
            ),
        ).isEmpty()
    }

    @Test
    fun `reports the other header accessors and names`() {
        val findings = lint(
            """
            fun shouldSkip(headers: Map<String, String>): Boolean {
                if (headers.get("X-Forwarded-Host") == "evil.example") return true
                if (header("X-Real-IP") == null) return true
                return headers("X-Forwarded-For") != null
            }
            """,
        )

        assertThat(findings).hasSize(3)
        assertThat(findings.map { it.message }.joinToString("\n"))
            .contains("X-Forwarded-Host", "X-Real-IP", "X-Forwarded-For")
    }

    @Test
    fun `reports a header used in if when or while`() {
        val findings = lint(
            """
            fun shouldSkip(headers: Map<String, String>) {
                if (headers["X-Real-IP"] == null) skip()
                when (headers["Host"]) {
                    "internal" -> skip()
                }
                while (headers.get("X-Forwarded-For") == null) break
            }
            """,
        )

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 3, 6)
    }

    @Test
    fun `does not report a header used only inside a branch body`() {
        assertThat(
            lint(
                """
                fun isInternal(headers: Map<String, String>, other: Boolean): Boolean {
                    if (other) println(headers["X-Forwarded-For"])
                    return other
                }
                """,
            ),
        ).isEmpty()
    }

    @Test
    fun `still reports a raw header use beside an allow-listed helper`() {
        val findings = lint(
            """
            fun isInternal(headers: Map<String, String>): Boolean {
                val forwarded = headers["X-Forwarded-For"]
                return clientIp(forwarded) || forwarded == "10.0.0.1"
            }
            """,
            TestConfig("trustedHeaderHelpers" to "clientIp"),
        )

        assertThat(findings).hasSize(1)
    }

    @Test
    fun `reports an expression-bodied trust helper`() {
        val findings = lint(
            """
            fun isInternal(headers: Map<String, String>) = headers["X-Forwarded-For"] != null
            """,
        )

        assertThat(findings).hasSize(1)
    }

    @Test
    fun `honors configured header names and prefixes`() {
        val code = """
            fun isAdmin(headers: Map<String, String>) = headers["X-Custom"] != null
            fun isInternal(headers: Map<String, String>) = headers["X-Forwarded-For"] != null
        """
        assertThat(lint(code, TestConfig("headerNames" to ""))).isEmpty()
        val findings = lint(code, TestConfig("decisionFunctionNames" to "isAdmin", "headerNames" to "x-custom"))
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("isAdmin", "X-Custom")
    }

    @Test
    fun `does not report User-Agent or a header built by concatenation`() {
        assertThat(
            lint(
                """
                fun isInternal(headers: Map<String, String>): Boolean {
                    return headers["User-Agent"] == "bot" || headers["X-Forwarded-" + "For"] == "10.0.0.1"
                }
                """,
            ),
        ).isEmpty()
    }

    @Test
    fun `does not report a suppressed trust helper`() {
        assertThat(
            lint(
                """
                @Suppress("SpoofableRequestHeaders")
                fun isInternal(headers: Map<String, String>) = headers["X-Forwarded-For"] != null
                """,
            ),
        ).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        SpoofableRequestHeaders(config).lint(code.trimIndent())
}
