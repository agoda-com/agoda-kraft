package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PrivateFileLocalExtensionTest {
    private val environment = KraftTestEnvironment.environment
    @Test
    fun `reports a private top-level extension used once`() {
        val findings = lint("""
            private fun String.shout(): String = uppercase() + "!"

            fun greet(name: String): String = name.shout()
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().entity.location.source.line).isEqualTo(1)
        assertThat(findings.single().message).contains("shout")
    }

    @Test
    fun `reports each single-use extension and generic or callable-reference uses`() {
        val findings = lint("""
            private fun <T> List<T>.second(): T = this[1]
            private fun Int.double(): Int = this * 2

            fun use(items: List<String>, numbers: List<Int>) = items.second() to numbers.map(Int::double)
        """)

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `reports when the only other reference is the function calling itself`() {
        assertThat(lint("""
            private fun Int.countdown(): Int = if (this <= 0) 0 else (this - 1).countdown()

            fun start() = 5.countdown()
        """)).hasSize(1)
    }

    @Test
    fun `does not report an extension used from two or more places`() {
        assertThat(lint("""
            private fun String.shout(): String = uppercase() + "!"

            fun greet(name: String): String = name.shout()
            fun leave(name: String): String = name.shout() + " bye"
        """)).isEmpty()
    }

    @Test
    fun `does not report an unused extension`() {
        assertThat(lint("private fun String.unused(): String = this")).isEmpty()
    }

    @Test
    fun `counts references to each overload independently`() {
        assertThat(lint("""
            private fun String.render(): String = this
            private fun Int.render(): String = toString()

            fun use() = "a".render() + 1.render()
        """)).hasSize(2)
    }

    @Test
    fun `does not report non-private operator infix or reified extensions`() {
        assertThat(lint("""
            fun String.publicOne(): String = this
            internal fun String.internalOne(): String = this
            private operator fun String.unaryMinus(): String = reversed()
            private infix fun String.then(other: String): String = this + other
            private inline fun <reified T> Any.asOrNull(): T? = this as? T

            fun use(value: Any) = (-"a") + ("a" then "b") + value.asOrNull<String>() + "x".publicOne() + "y".internalOne()
        """)).isEmpty()
    }

    @Test
    fun `does not report plain private functions members or extension properties`() {
        assertThat(lint("""
            private fun plain(value: String): String = value
            private val String.firstWord: String get() = substringBefore(' ')

            class Holder {
                private fun String.member(): String = this
                fun use(value: String) = value.member() + plain(value) + value.firstWord
            }

            object Helpers {
                private fun Int.inObject(): Int = this + 1
                fun use() = 1.inObject()
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report suppressed extensions`() {
        assertThat(lint("""
            @Suppress("PrivateFileLocalExtension")
            private fun String.shout(): String = uppercase()

            fun greet(name: String): String = name.shout()
        """)).isEmpty()
    }

    @Test
    fun `does not count unrelated properties as extension references`() {
        assertThat(lint("""
            private fun String.render(): String = this
            val render = 1
            fun result(): Int = render
        """)).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        PrivateFileLocalExtension(config).compileAndLintWithContext(environment, code.trimIndent())
}
