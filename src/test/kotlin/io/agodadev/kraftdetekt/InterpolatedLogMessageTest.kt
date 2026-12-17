package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class InterpolatedLogMessageTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports interpolated and concatenated messages at every level`() {
        val findings = lint("""
            import org.slf4j.Logger

            fun test(logger: Logger, item: String, count: Int) {
                logger.trace("item=${'$'}item")
                logger.debug("item=${'$'}{item.length}")
                logger.info("item=" + item)
                logger.warn("count: " + count + " items")
                logger.error("item=${'$'}item", IllegalStateException("boom"))
                logger.info("item {} = ${'$'}item", count)
            }
        """)

        assertThat(findings).hasSize(6)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("InterpolatedLogMessage")
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7, 8, 9)
    }

    @Test
    fun `reports the message after a marker`() {
        val findings = lint("""
            import org.slf4j.Logger
            import org.slf4j.Marker

            fun test(logger: Logger, marker: Marker, item: String) {
                logger.info(marker, "item=${'$'}item")
                logger.info(marker, "item=" + item)
            }
        """)

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `does not report constants or parameterized messages`() {
        assertThat(lint("""
            import org.slf4j.Logger

            const val PREFIX = "item"

            fun test(logger: Logger, item: String, error: Throwable) {
                logger.info("started")
                logger.info("item={}", item)
                logger.warn("item={} failed", item, error)
                logger.error("failed", error)
                logger.info("a" + "b")
                logger.info("${'$'}PREFIX started")
                logger.info(PREFIX + " started")
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report an interpolated marker or a message built elsewhere`() {
        assertThat(lint("""
            import org.slf4j.Logger
            import org.slf4j.Marker

            fun test(logger: Logger, marker: Marker, item: String) {
                logger.info(marker, "constant")
                logger.info(marker, "item={}", item)
                val message = "item=${'$'}item"
                logger.info(message)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report other loggers or other methods`() {
        assertThat(lint("""
            import org.slf4j.Logger

            class LookalikeLogger {
                fun info(message: String) = Unit
            }

            class LambdaLogger {
                fun info(message: () -> String) = Unit
            }

            fun test(slf4j: Logger, other: LookalikeLogger, lambda: LambdaLogger, item: String) {
                other.info("item=${'$'}item")
                lambda.info { "item=${'$'}item" }
                println("item=${'$'}item")
                if (slf4j.isInfoEnabled) slf4j.info("started")
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report suppressed calls`() {
        assertThat(lint("""
            import org.slf4j.Logger

            @Suppress("InterpolatedLogMessage")
            fun test(logger: Logger, item: String) {
                logger.info("item=${'$'}item")
            }
        """)).isEmpty()
    }

    @Test
    fun `describes formatting without assuming the call is unguarded`() {
        val findings = lint("""
            import org.slf4j.Logger
            fun log(logger: Logger, item: String) {
                if (logger.isDebugEnabled) logger.debug("item=" + item)
            }
        """)
        assertThat(findings.single().message).contains("built with a string template or '+'", "'{}' placeholders")
            .doesNotContain("before checking")
    }

    private fun lint(code: String) =
        InterpolatedLogMessage(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
