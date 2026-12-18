package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RedundantReturnVariableTest {
    @Test
    fun `reports a variable that is returned immediately`() {
        val findings = lint("""
            fun total(a: Int, b: Int): Int {
                val sum = a + b
                return sum
            }

            fun branch(flag: Boolean): String {
                if (flag) {
                    val text = "yes"
                    return text
                }
                return "no"
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 8)
        assertThat(findings.first().message).contains("'sum'")
    }

    @Test
    fun `reports control flow initializers as well`() {
        assertThat(lint("""
            fun pick(flag: Boolean): Int {
                val chosen = if (flag) 1 else 2
                return chosen
            }
            fun kind(value: Any): String {
                val label = when (value) {
                    is String -> "text"
                    else -> "other"
                }
                return label
            }
            fun parse(text: String): Int {
                val number = try {
                    text.toInt()
                } catch (e: NumberFormatException) {
                    0
                }
                return number
            }
        """)).hasSize(3)
    }

    @Test
    fun `reports a variable that ends a branch used as the function result`() {
        val findings = lint("""
            fun pick(flag: Boolean): Int = if (flag) {
                val one = compute()
                one
            } else {
                0
            }

            fun kind(value: Int): String {
                return when (value) {
                    1 -> {
                        val name = "one".uppercase()
                        name
                    }
                    else -> "other"
                }
            }

            fun compute() = 1
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 11)
    }

    @Test
    fun `does not report locals with an explicit type that may supply context`() {
        assertThat(lint("""
            fun widened(a: Int): Long {
                val value: Long = a.toLong()
                return value
            }

            fun lambda(): Any {
                val result: (Int) -> Int = { it + 1 }
                return result
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report mutable variables or variables used elsewhere`() {
        assertThat(lint("""
            fun mutable(): Int {
                var count = 1
                return count
            }
            fun reused(a: Int): Int {
                val sum = a + 1
                println(sum)
                return sum
            }
            fun interpolated(a: Int): String {
                val sum = a + 1
                println("${'$'}sum")
                return "x"
            }
            fun captured(a: Int): () -> Int {
                val sum = a + 1
                return { sum }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report when another statement sits between declaration and return`() {
        assertThat(lint("""
            fun logged(a: Int): Int {
                val sum = a + 1
                println("computed")
                return sum
            }
            fun other(a: Int): Int {
                val sum = a + 1
                val product = a * 2
                println(product)
                return sum
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report delegates destructuring modifiers or a different returned expression`() {
        assertThat(lint("""
            fun delegated(): Int {
                val value by lazy { 1 }
                return value
            }
            fun destructured(): Int {
                val (first, _) = 1 to 2
                return first
            }
            fun annotated(): Int {
                @Suppress("UNUSED_VARIABLE")
                val annotated = 1
                return annotated
            }
            fun wrapped(a: Int): Int {
                val sum = a + 1
                return sum + 1
            }
            fun mismatched(a: Int): Int {
                val sum = a + 1
                return a
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report inside lambdas or when the value is not the function result`() {
        assertThat(lint("""
            fun mapped(values: List<Int>): List<Int> = values.map {
                val doubled = it * 2
                doubled
            }
            fun returning(values: List<Int>): Int {
                values.forEach {
                    val doubled = it * 2
                    return doubled
                }
                return 0
            }
            fun block(flag: Boolean) {
                if (flag) {
                    val unused = 1
                    unused
                }
            }
            fun withFinally(): Int {
                try {
                    return 1
                } finally {
                    val cleanup = 2
                    cleanup
                }
            }
            fun runBlock(): Int = run {
                val result = 1
                result
            }
        """)).isEmpty()
    }

    private fun lint(code: String) = RedundantReturnVariable(Config.empty).lint(code.trimIndent())
}
