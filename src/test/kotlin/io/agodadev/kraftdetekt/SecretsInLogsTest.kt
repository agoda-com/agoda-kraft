package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SecretsInLogsTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports sensitive values in slf4j messages and formatting`() {
        val findings = lint("""
            import org.slf4j.Logger
            fun log(logger: Logger, token: String, password: String) {
                val alias = token
                logger.trace(token)
                logger.debug("value {}", alias)
                logger.info("value=${'$'}password")
                logger.warn("value=" + token)
                logger.error("value {}", token.toString())
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7, 8)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("SecretsInLogs")
        assertThat(findings.first().message)
            .startsWith("AG021: Logs can retain credentials and private request data.")
            .contains("Replace this value with a non-sensitive field, such as a request ID.")
    }

    @Test
    fun `reports kotlin logging and diagnostic context values`() {
        val findings = lint("""
            import mu.KotlinLogging
            import mu.withLoggingContext
            import org.slf4j.MDC
            private val logger = KotlinLogging.logger {}
            fun log(token: String) {
                logger.info { "token=${'$'}token" }
                logger.warn(token)
                MDC.put("value", token)
                withLoggingContext("value" to token) { logger.info { "inside" } }
                MDC.putCloseable("value", token).close()
                withLoggingContext("safe" to "public") { token }
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(6, 7, 8, 9, 10)
    }

    @Test
    fun `reports whole requests and collections including aliases`() {
        val findings = lint("""
            import org.slf4j.Logger
            import io.ktor.server.request.ApplicationRequest
            import jakarta.servlet.http.HttpServletRequest
            import org.springframework.http.HttpEntity
            fun log(logger: Logger, ktor: ApplicationRequest, servlet: HttpServletRequest, entity: HttpEntity<String>) {
                val requestAlias = ktor
                val headerAlias = ktor.headers
                logger.info("{}", requestAlias)
                logger.info("{}", headerAlias)
                logger.info("{}", ktor.queryParameters)
                logger.info("{}", servlet.cookies)
                logger.info("{}", servlet.parameterMap)
                logger.info("{}", entity.body)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(8, 9, 10, 11, 12, 13)
    }

    @Test
    fun `accepts fields and configured safe projections`() {
        val findings = lint("""
            import org.slf4j.Logger
            import jakarta.servlet.http.HttpServletRequest
            data class Record(val id: String, val token: String)
            fun Record.redacted(): String = id
            fun log(logger: Logger, request: HttpServletRequest, record: Record, TokenType: String, tokenCount: Int) {
                logger.info("{} {} {}", record.id, TokenType, tokenCount)
                logger.info("{}", record.redacted())
                logger.info("{}", request.method)
                logger.info("{}", record.token)
            }
        """, TestConfig("safeProjectionMethods" to "redacted"))
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(9)
    }

    @Test
    fun `supports custom sensitive names without matching unrelated loggers`() {
        val findings = lint("""
            import org.slf4j.Logger
            class Other { fun info(value: String) {} }
            fun log(logger: Logger, other: Other, credential: String, token: String) {
                logger.info(credential)
                logger.info(token)
                other.info(credential)
            }
        """, TestConfig("sensitiveNameParts" to "credential"))
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4)
    }

    private fun lint(code: String, config: Config = Config.empty) =
        SecretsInLogs(config).compileAndLintWithContext(environment, code.trimIndent())
}
