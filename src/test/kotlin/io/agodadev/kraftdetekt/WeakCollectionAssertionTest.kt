package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class WeakCollectionAssertionTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports emptiness checks on collections maps and arrays`() {
        val findings = lint("""
            import org.junit.jupiter.api.Assertions.assertFalse
            import org.junit.jupiter.api.Assertions.assertTrue

            fun test(items: List<String>, byKey: Map<String, Int>, values: Array<Int>) {
                assertTrue(items.isNotEmpty())
                assertTrue(byKey.isNotEmpty(), "expected entries")
                assertTrue(values.isEmpty())
                assertFalse(items.isEmpty())
                assertFalse(items.isNotEmpty(), "expected empty collection")
            }
        """)

        assertThat(findings).hasSize(5)
        assertThat(findings.map { it.issue.id }.distinct()).containsExactly("WeakCollectionAssertion")
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(5, 6, 7, 8, 9)
        assertThat(findings.map { it.message }.distinct().single())
            .contains("only checks whether the collection is empty", "unless emptiness is what the test is about")
    }

    @Test
    fun `reports Kotlin test assertions and aliased imports`() {
        val findings = lint("""
            import kotlin.test.assertTrue as expectTrue
            import kotlin.test.assertFalse

            fun test(items: Set<String>) {
                expectTrue(items.isNotEmpty())
                assertFalse(items.isEmpty())
            }
        """)

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `reports size comparisons`() {
        val findings = lint("""
            import kotlin.test.assertTrue

            fun test(items: List<String>, values: IntArray, byKey: Map<String, Int>) {
                assertTrue(items.size > 0)
                assertTrue(items.size >= 1)
                assertTrue(values.size != 0)
                assertTrue(0 < byKey.size)
                assertTrue((items.size == 0))
            }
        """)

        assertThat(findings).hasSize(5)
    }

    @Test
    fun `reports a fragment search in a joined collection`() {
        val findings = lint("""
            import kotlin.test.assertTrue

            fun test(items: List<String>) {
                assertTrue(items.joinToString(",").contains("a"))
                assertTrue(items.map { it.uppercase() }.joinToString().contains("A", ignoreCase = true))
            }
        """)

        assertThat(findings).hasSize(2)
        assertThat(findings.first().message).contains("joinToString()", "part of an element", "assertEquals")
    }

    @Test
    fun `does not report strong assertions or other comparisons`() {
        assertThat(lint("""
            import kotlin.test.assertContentEquals
            import kotlin.test.assertEquals
            import kotlin.test.assertTrue

            fun test(items: List<String>) {
                assertEquals(listOf("a"), items)
                assertContentEquals(listOf("a"), items)
                assertEquals(1, items.size)
                assertTrue(items.size > 1)
                assertTrue(items.size < 10)
                assertTrue(items.contains("a"))
                assertTrue(items.joinToString().isNotEmpty())
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report strings or lookalike types`() {
        assertThat(lint("""
            import kotlin.test.assertTrue

            class Basket { fun isNotEmpty() = true; fun isEmpty() = false; val size = 3 }

            fun test(text: String, builder: StringBuilder, basket: Basket) {
                assertTrue(text.isNotEmpty())
                assertTrue(text.isEmpty())
                assertTrue(builder.isNotEmpty())
                assertTrue(text.length > 0)
                assertTrue(basket.isNotEmpty())
                assertTrue(basket.size > 0)
                assertTrue(text.contains("a"))
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report assertion functions from other packages`() {
        assertThat(lint("""
            package sample

            fun assertTrue(condition: Boolean) = check(condition)

            fun test(items: List<String>) {
                assertTrue(items.isNotEmpty())
                check(items.isNotEmpty())
                require(items.size > 0)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report lambda assertions safe calls negations or stored conditions`() {
        assertThat(lint("""
            import kotlin.test.assertTrue

            fun test(items: List<String>, maybe: List<String>?) {
                assertTrue { items.isNotEmpty() }
                assertTrue(maybe?.isNotEmpty() == true)
                assertTrue(!items.isEmpty())
                val notEmpty = items.isNotEmpty()
                assertTrue(notEmpty)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report suppressed assertions`() {
        assertThat(lint("""
            import kotlin.test.assertTrue

            @Suppress("WeakCollectionAssertion")
            fun test(items: List<String>) {
                assertTrue(items.isNotEmpty())
            }
        """)).isEmpty()
    }

    private fun lint(code: String) =
        WeakCollectionAssertion(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
