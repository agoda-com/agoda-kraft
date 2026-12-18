package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ManualExceptionAssertionTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports a JUnit fail followed by assertions on the caught exception`() {
        val findings = lint("""
            import org.junit.jupiter.api.Assertions.fail as expectedExceptionNotThrown
            import org.junit.jupiter.api.Assertions.assertEquals

            fun test() {
                try {
                    check(false)
                    expectedExceptionNotThrown<Unit>("expected exception")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                }
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().issue.id).isEqualTo("ManualExceptionAssertion")
        assertThat(findings.single().entity.location.source.line).isEqualTo(5)
    }

    @Test
    fun `reports Kotlin test assertions`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.fail

            fun test() {
                try {
                    check(false)
                    fail("expected exception")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                }
            }
        """)).hasSize(1)
    }

    @Test
    fun `does not report dedicated assertions or an unrelated fail function`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertFailsWith

            fun fail(message: String) { println(message) }

            fun test() {
                assertFailsWith<IllegalStateException> { check(false) }
                try {
                    check(false)
                    fail("not the test framework")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report cleanup multiple catches broad catches or recovery`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.fail

            fun test() {
                try {
                    check(false)
                    fail("expected exception")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                } finally {
                    println("cleanup")
                }
                try {
                    check(false)
                    fail("expected exception")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                } catch (e: IllegalArgumentException) {
                    assertEquals("other", e.message)
                }
                try {
                    check(false)
                    fail("expected exception")
                } catch (e: Throwable) {
                    assertEquals("stop", e.message)
                }
                try {
                    check(false)
                    fail("expected exception")
                } catch (e: IllegalStateException) {
                    println("recovering")
                    assertEquals("stop", e.message)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a try whose value is assigned`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.fail

            fun test() {
                val result = try {
                    check(false)
                    fail("expected exception")
                } catch (e: IllegalStateException) {
                    assertEquals("stop", e.message)
                }
                println(result)
            }
        """)).isEmpty()
    }

    @Test
    fun `reports Kotlin JUnit fail with a JUnit catch assertion`() {
        assertThat(lint("""
            import org.junit.jupiter.api.Assertions.assertEquals
            import org.junit.jupiter.api.fail
            fun act() { error("boom") }
            fun test() {
                try {
                    act()
                    fail("expected")
                } catch (e: IllegalStateException) {
                    assertEquals("boom", e.message)
                }
            }
        """)).hasSize(1)
    }

    private fun lint(code: String) =
        ManualExceptionAssertion(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
