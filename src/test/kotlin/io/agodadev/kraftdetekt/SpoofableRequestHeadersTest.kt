package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Finding
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SpoofableRequestHeadersTest {
    private fun lint(code: String, config: Config = Config.empty): List<Finding> =
        SpoofableRequestHeaders(config).compileAndLintWithContext(KraftTestEnvironment.environment, code)

    @Test
    fun `reports servlet headers used in decisions through immutable aliases`() {
        val findings = lint("""
            import jakarta.servlet.http.HttpServletRequest
            const val FORWARDED = "X-Forwarded-For"
            fun isInternalIp(request: HttpServletRequest): Boolean {
                val header = request.getHeader(FORWARDED)
                val alias = header?.trim()
                if (alias == "internal") return true
                return false
            }
            fun isTrustedHost(request: HttpServletRequest) = request.getHeader("hOsT") == "internal"
            fun shouldSkipCheck(request: HttpServletRequest): Boolean {
                if (request.getHeader("X-Real-IP") == "internal") return true
                return false
            }
        """)
        assertThat(findings).hasSize(3)
        assertThat(findings.first().message)
            .startsWith("AG023: The client can set this header, so it does not prove who sent the request.")
            .contains("Use the authenticated caller's identity for this decision.")
    }

    @Test
    fun `ignores logging storage unrelated branches and non HTTP readers`() {
        assertThat(lint("""
            import jakarta.servlet.http.HttpServletRequest
            class Other { fun getHeader(name: String): String = name }
            fun isInternal(request: HttpServletRequest, other: Other, enabled: Boolean): Boolean {
                val stored = request.getHeader("Host")
                println(request.getHeader("X-Forwarded-For"))
                if (enabled) return other.getHeader("Host") == "internal"
                return false
            }
            fun isTrustedLog(request: HttpServletRequest) = println(request.getHeader("Host"))
            fun ordinary(request: HttpServletRequest) = request.getHeader("Host") == "internal"
        """)).isEmpty()
    }

    @Test
    fun `resolves ktor and legacy servlet APIs`() {
        assertThat(lint("""
            import io.ktor.http.Headers
            import javax.servlet.http.HttpServletRequest
            fun isTrustedKtor(headers: Headers) = headers["X-Forwarded-Host"] == "inside"
            fun isTrustedServlet(request: HttpServletRequest) = request.getHeader("Host") == "inside"
            fun isTrustedOther(headers: Headers) = headers["Accept"] == "inside"
        """)).hasSize(2)
    }

    @Test
    fun `recognizes resolved request header annotations`() {
        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestHeader
            fun isTrusted(@RequestHeader("X-Real-IP") ip: String) = ip == "inside"
            fun isInternal(@RequestHeader("Host") host: String): Boolean {
                println(host)
                return false
            }
            fun isTrustedOther(@RequestHeader("Accept") accept: String) = accept == "inside"
        """)).hasSize(1)
    }

    @Test
    fun `honors custom headers function prefixes and resolved trusted helpers`() {
        val config = TestConfig(
            "headerNames" to "x-custom, x-another",
            "decisionFunctionNames" to "verify",
            "trustedHeaderHelpers" to "safeHeader, safeExtension",
        )
        assertThat(lint("""
            import jakarta.servlet.http.HttpServletRequest
            fun safeHeader(value: String?): String? = value
            fun String?.safeExtension(): String? = this
            fun verifyCaller(request: HttpServletRequest) = request.getHeader("X-Custom") == "inside"
            fun verifySafe(request: HttpServletRequest) = safeHeader(request.getHeader("x-custom")) == "inside"
            fun verifySafeExtension(request: HttpServletRequest) = request.getHeader("x-custom").safeExtension() == "inside"
            fun verifyOther(request: HttpServletRequest) = request.getHeader("Host") == "inside"
            fun isTrusted(request: HttpServletRequest) = request.getHeader("x-custom") == "inside"
        """, config)).hasSize(1)
    }
}
