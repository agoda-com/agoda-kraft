package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.rules.KotlinCoreEnvironmentTest
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.junit.jupiter.api.Test

@KotlinCoreEnvironmentTest
class NoTupleReturnInPublicApiTest(private val environment: KotlinCoreEnvironment) {
    @Test
    fun `reports direct tuples and resolved type aliases in configured API packages`() {
        val findings = lint("""
            package sample.api.v1

            typealias ItemKey = Pair<String, String>

            fun pair(): kotlin.Pair<String, String> = "a" to "b"
            fun key(): ItemKey? = null
            class Items {
                fun triple(): Triple<String, String, String> = Triple("a", "b", "c")
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(5, 6, 8)
    }

    @Test
    fun `does not report in an unconfigured package or a package that only shares a prefix`() {
        val code = "fun key(): Pair<String, String> = \"a\" to \"b\""
        assertThat(lint("package sample.apis\n$code")).isEmpty()
        assertThat(lint("package sample.api\n$code", Config.empty)).isEmpty()
    }

    @Test
    fun `does not report local internal private or protected functions or members of hidden types`() {
        assertThat(lint("""
            package sample.api

            private fun privateKey(): Pair<String, String> = "a" to "b"
            internal fun internalKey(): Pair<String, String> = "a" to "b"
            fun outer() {
                fun localKey(): Pair<String, String> = "a" to "b"
                println(localKey())
            }
            private class Hidden {
                fun key(): Pair<String, String> = "a" to "b"
                class Nested {
                    fun key(): Pair<String, String> = "a" to "b"
                }
            }
            internal class Internal {
                fun key(): Pair<String, String> = "a" to "b"
            }
            open class PublicType {
                protected fun key(): Pair<String, String> = "a" to "b"
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report overrides inferred returns nested tuples or unrelated types named Pair`() {
        assertThat(lint("""
            package sample.api

            import java.util.function.Supplier

            class Implementation : Supplier<kotlin.Pair<String, String>> {
                override fun get(): kotlin.Pair<String, String> = "a" to "b"
            }
            data class Pair(val left: String, val right: String)

            fun named(): Pair = Pair("a", "b")
            fun inferred() = "a" to "b"
            fun nested(): List<kotlin.Pair<String, String>> = listOf("a" to "b")
        """)).isEmpty()
    }

    private fun lint(code: String, config: Config = TestConfig("packages" to listOf("sample.api"))) =
        NoTupleReturnInPublicApi(config).compileAndLintWithContext(environment, code.trimIndent())
}
