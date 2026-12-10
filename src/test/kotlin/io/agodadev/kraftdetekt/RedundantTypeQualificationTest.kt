package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.rules.KotlinCoreEnvironmentTest
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.junit.jupiter.api.Test

@KotlinCoreEnvironmentTest
class RedundantTypeQualificationTest(private val environment: KotlinCoreEnvironment) {
    @Test
    fun `reports a qualified type that can use its existing import`() {
        val findings = lint("""
            import java.time.Instant

            fun read(): java.time.Instant = Instant.EPOCH
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().entity.location.source.line).isEqualTo(3)
        assertThat(findings.single().message).contains("Instant")
    }

    @Test
    fun `reports qualified imported types in parameters and property type arguments`() {
        assertThat(lint("""
            import java.time.Instant

            val timestamps: List<java.time.Instant?> = emptyList()
            fun read(value: java.time.Instant) = value
        """)).hasSize(2)
    }

    @Test
    fun `keeps the qualifier if a nested class or type parameter shadows the import`() {
        assertThat(lint("""
            import java.time.Instant

            class Scope {
                class Instant

                fun read(): java.time.Instant = java.time.Instant.EPOCH
            }

            fun <Instant> read(): java.time.Instant = java.time.Instant.EPOCH
        """)).isEmpty()
    }

    @Test
    fun `does not suggest a new import or rewrite references to an alias`() {
        assertThat(lint("""
            import java.time.Instant as JavaInstant

            fun read(): java.time.Instant = JavaInstant.EPOCH
            fun duration(): java.time.Duration = java.time.Duration.ZERO
        """)).isEmpty()
    }

    @Test
    fun `keeps a qualifier when an existing import names another type`() {
        assertThat(lint("""
            import java.sql.Date

            val local: Date = Date(0)
            val other: java.util.Date = java.util.Date(0)
        """)).isEmpty()
    }

    @Test
    fun `does not inspect body-local types even when their containing function is top level`() {
        assertThat(lint("""
            import java.time.Instant

            fun read() {
                val local: java.time.Instant = Instant.EPOCH
                println(local)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not flatten a nested type with an explicitly parameterized owner`() {
        assertThat(lint("""
            class Box<T> {
                inner class Item
            }

            fun read(value: Box<String>.Item) = value
        """)).isEmpty()
    }

    private fun lint(code: String) =
        RedundantTypeQualification(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
