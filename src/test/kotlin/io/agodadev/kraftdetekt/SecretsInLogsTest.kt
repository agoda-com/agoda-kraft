package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SecretsInLogsTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `flags a token and an apiKey and does not flag TokenType or tokenCount`() {
        val findings = lint("""
            import org.slf4j.Logger

            fun log(
                logger: Logger,
                token: String,
                user_token: String,
                token_id: String,
                apiKey: String,
                TokenType: String,
                tokenCount: Int,
                cookies: String,
            ) {
                logger.trace("{}", token)
                logger.debug("{}", user_token)
                logger.info("{}", token_id)
                logger.warn("{}", apiKey)
                logger.error("{}", TokenType)
                logger.info("{}", tokenCount)
                logger.info("{}", cookies)
                logger.info("password={}")
                logger.info("{}", "token")
            }
        """)

        assertThat(findings).hasSize(4)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("SecretsInLogs")
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(13, 14, 15, 16)
        assertThat(findings[0].message)
            .startsWith("AG021: ")
            .contains("secret or a whole request", "safeProjectionMethods")
            .endsWith(" See https://agoda-com.github.io/agoda-kraft/AG021/")
        assertThat(findings[0].issue.severity.name).isEqualTo("Warning")
    }

    @Test
    fun `flags a whole request and a headers collection`() {
        val findings = lint("""
            import io.ktor.server.application.ApplicationCall
            import io.ktor.server.request.ApplicationRequest
            import io.ktor.server.response.ApplicationResponse
            import org.slf4j.Logger

            fun log(
                logger: Logger,
                call: ApplicationCall,
                request: ApplicationRequest,
                response: ApplicationResponse,
            ) {
                logger.info("{}", request)
                logger.info("{}", call)
                logger.info("{}", response)
                logger.info("{}", request.headers)
                logger.info("{}", call.parameters)
                logger.info("headers={}", request.headers)
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(12, 13, 14, 15, 16, 17)
    }

    @Test
    fun `does not flag a non-sensitive field`() {
        assertThat(lint("""
            import io.ktor.server.request.ApplicationRequest
            import org.slf4j.Logger

            val ApplicationRequest.itemId: String
                get() = "item-1"

            fun log(logger: Logger, request: ApplicationRequest, token: String, requestId: String) {
                logger.info("{}", request.itemId)
                logger.info("id={}", request.itemId)
                logger.info("{}", token.length)
                logger.info("{}", requestId)
                logger.info("user={}", "${'$'}{request.itemId}")
            }
        """)).isEmpty()
    }

    @Test
    fun `accepts a call through a configured safe projection`() {
        val code = """
            import io.ktor.server.request.ApplicationRequest
            import org.slf4j.Logger

            fun ApplicationRequest.toSafeLog(): String = "ok"

            fun toSafeLog(request: ApplicationRequest): String = "ok"

            fun log(logger: Logger, request: ApplicationRequest) {
                logger.info("{}", request.toSafeLog())
                logger.info("{}", toSafeLog(request))
                logger.info("{}", request)
            }
        """.trimIndent()

        assertThat(lint(code).map { it.entity.location.source.line }).containsExactly(9, 10, 11)
        assertThat(
            lint(code, TestConfig("safeProjectionMethods" to "toSafeLog")).map { it.entity.location.source.line },
        ).containsExactly(11)
        assertThat(
            lint(code, TestConfig("safeProjectionMethods" to "ToSafeLog")).map { it.entity.location.source.line },
        ).containsExactly(11)
    }

    @Test
    fun `reads comma-separated name parts and drops blanks`() {
        val code = """
            import org.slf4j.Logger

            fun log(logger: Logger, token: String, pin: String, apiKey: String) {
                logger.info("{}", token)
                logger.info("{}", pin)
                logger.info("{}", apiKey)
            }
        """.trimIndent()

        assertThat(lint(code, TestConfig("sensitiveNameParts" to " pin , , TOKEN ")).map { it.entity.location.source.line })
            .containsExactly(4, 5)
        assertThat(lint(code, TestConfig("sensitiveNameParts" to ""))).isEmpty()
        assertThat(lint(code, Config.empty).map { it.entity.location.source.line }).containsExactly(4, 6)
    }

    @Test
    fun `flags kotlin-logging messages including lambdas`() {
        val findings = lint("""
            import mu.KLogger

            fun log(logger: KLogger, token: String, itemId: String) {
                logger.info("{}", token)
                logger.error { "user=${'$'}token" }
                logger.debug { token }
                logger.warn { itemId }
                logger.trace { "id=${'$'}itemId" }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6)
    }

    @Test
    fun `flags MDC and withLoggingContext entries and not the context body`() {
        val findings = lint("""
            import mu.withLoggingContext
            import org.slf4j.Logger
            import org.slf4j.MDC

            fun log(logger: Logger, token: String, itemId: String, password: String) {
                MDC.put("user", token)
                MDC.put("user", itemId)
                withLoggingContext("user" to password) {
                    val tokenCopy = token
                    println(tokenCopy)
                }
                withLoggingContext("user" to itemId) {
                    logger.info("{}", token)
                }
                logger.info("{}", itemId)
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(6, 8, 13)
    }

    @Test
    fun `flags a servlet request, its cookies, and its parameter map`() {
        val findings = lint("""
            import jakarta.servlet.http.HttpServletRequest
            import org.slf4j.Logger

            fun log(logger: Logger, request: HttpServletRequest, itemId: String) {
                logger.info("{}", request)
                logger.info("{}", request.cookies)
                logger.info("{}", request.getParameterMap())
                logger.info("{}", request.parameterMap)
                logger.info("{}", itemId)
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(5, 6, 7, 8)
    }

    @Test
    fun `flags an interpolated secret and a concatenated one`() {
        val findings = lint("""
            import org.slf4j.Logger

            fun log(logger: Logger, token: String, itemId: String) {
                logger.info("user=${'$'}token id=${'$'}itemId")
                logger.info("user=" + token)
                logger.info("user=" + itemId)
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5)
    }

    @Test
    fun `does not flag other methods or a string named request`() {
        assertThat(lint("""
            import mu.KotlinLogging
            import org.slf4j.Logger

            class Lookalike {
                fun info(message: String) = Unit
            }

            fun log(logger: Logger, other: Lookalike, request: String, token: String) {
                other.info(token)
                println(token)
                logger.info("{}", request)
                logger.isInfoEnabled
                KotlinLogging.logger("test")
                KotlinLogging.logger { }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a suppressed call`() {
        assertThat(lint("""
            import org.slf4j.Logger

            @Suppress("SecretsInLogs")
            fun log(logger: Logger, token: String) {
                logger.info("{}", token)
            }
        """)).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        SecretsInLogs(config).compileAndLintWithContext(environment, code.trimIndent())
}
