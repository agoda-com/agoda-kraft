package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LogCaughtExceptionWithCauseTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports message only logging through a format argument or interpolation`() {
        val findings = LogCaughtExceptionWithCause(Config.empty).compileAndLintWithContext(environment, """
            import java.io.IOException
            import org.slf4j.Logger

            fun read(logger: Logger, operation: () -> Unit) {
                try {
                    operation()
                } catch (error: IOException) {
                    logger.error("Failed: {}", error.message)
                    logger.warn("Failed: ${'$'}{error.localizedMessage}")
                    logger.error("Failed: {} {}", error, error.message)
                }
            }
        """.trimIndent())

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(8, 9, 10)
        assertThat(findings[0].issue.description)
            .startsWith("AG004: Logging a caught exception's message without the exception loses the stack trace.")
            .endsWith(" See https://agoda-com.github.io/agoda-kraft/AG004/")
        assertThat(findings[0].message)
            .startsWith("AG004: ")
            .contains("SLF4J error", "'error'", "where it failed", "last logger argument", "stack trace")
            .endsWith(" See https://agoda-com.github.io/agoda-kraft/AG004/")
        assertThat(findings[1].message).contains("SLF4J warn", "'error'")
    }

    @Test
    fun `allows a cause or an alias passed as the final argument`() {
        assertThat(lint("""
            logger.error("Failed", error)
            logger.error("Failed: {}", error.message, error)
            val cause: Throwable = error
            logger.warn("Failed: ${'$'}{error.localizedMessage}", cause)
        """)).isEmpty()
    }

    @Test
    fun `ignores unrelated messages lower log levels and other loggers`() {
        assertThat(lint("""
            val other = IOException("elsewhere")
            logger.warn("Other: {}", other.message)
            logger.error("Operation failed")
            logger.info("Failed: {}", error.message)
            fun warn(message: String?) = Unit
            warn(error.message)
            listOf(other).forEach { error -> logger.error(error.message) }
        """)).isEmpty()
    }

    @Test
    fun `ignores calls suppressed for deliberate message only logging`() {
        assertThat(lint("""
            @Suppress("LogCaughtExceptionWithCause")
            val logged = logger.error("Expected failure: {}", error.message)
        """)).isEmpty()
    }

    private fun lint(body: String) = LogCaughtExceptionWithCause(Config.empty)
        .compileAndLintWithContext(environment, """
            import java.io.IOException
            import org.slf4j.Logger

            fun read(logger: Logger, operation: () -> Unit) {
                try {
                    operation()
                } catch (error: IOException) {
                    ${body.trimIndent()}
                }
            }
        """.trimIndent())
}
