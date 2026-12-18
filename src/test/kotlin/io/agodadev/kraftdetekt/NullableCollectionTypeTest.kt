package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class NullableCollectionTypeTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports nullable standard collections in return types parameters and properties`() {
        val findings = lint("""
            fun names(): List<String>? = null
            fun total(values: Set<Int>?): Int = values?.size ?: 0
            fun index(): MutableMap<String, Int>? = null
            fun all(items: Collection<String>?, more: Iterable<String>?) = Unit

            val tags: List<String>? = null
            var cache: MutableList<String>? = null

            class Holder(val ids: Set<Long>?, plain: List<String>?) {
                val labels: Map<String, String>? = null
            }
        """)

        assertThat(findings.map { it.entity.location.source.line })
            .containsExactly(1, 2, 3, 4, 4, 6, 7, 9, 10)
        assertThat(findings.first().message).contains("Return type of 'names'")
    }

    @Test
    fun `reports a type alias that resolves to a nullable standard collection`() {
        assertThat(lint("""
            typealias Names = List<String>

            fun names(): Names? = null
        """)).hasSize(1)
    }

    @Test
    fun `does not report non-null collections or nullable elements`() {
        assertThat(lint("""
            fun names(): List<String> = emptyList()
            fun maybe(): List<String?> = emptyList()
            fun values(input: Map<String, Int?>): Set<Int?> = input.values.toSet()
            val tags: List<String> = emptyList()
        """)).isEmpty()
    }

    @Test
    fun `does not report nullable arrays or other nullable types`() {
        assertThat(lint("""
            fun bytes(): ByteArray? = null
            fun names(values: Array<String>?): Array<String>? = values
            fun text(): String? = null
            val sequence: Sequence<String>? = null
        """)).isEmpty()
    }

    @Test
    fun `does not report user types that share a collection name`() {
        assertThat(lint("""
            class List<T>
            interface Map<K, V>

            fun items(): List<String>? = null
            fun lookup(map: Map<String, String>?) = Unit
            val set: kotlin.String? = null
        """)).isEmpty()
    }

    @Test
    fun `does not report overrides or main parameters`() {
        assertThat(lint("""
            @Suppress("NullableCollectionType")
            interface Source {
                val tags: List<String>?
                fun load(ids: Set<String>?): List<String>?
            }
            class Impl(override val tags: List<String>?) : Source {
                override fun load(ids: Set<String>?): List<String>? = null
            }
            class Other : Source {
                override val tags: List<String>? = null
                override fun load(ids: Set<String>?): List<String>? = null
            }
            fun main(args: List<String>?) = Unit
        """)).isEmpty()
    }

    @Test
    fun `does not report local variables or lambda parameters`() {
        assertThat(lint("""
            fun run(): Int {
                val local: List<String>? = null
                val handler: (List<String>?) -> Int = { it?.size ?: 0 }
                return handler(local)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report declarations with an allowed annotation`() {
        val code = """
            annotation class Optional
            annotation class Other

            @Optional
            fun names(): List<String>? = null
            fun total(@Optional values: Set<Int>?): Int = values?.size ?: 0
            @Optional
            val tags: List<String>? = null
            class Holder(@Optional val ids: Set<Long>?)
        """
        assertThat(lint(code, TestConfig("allowedAnnotations" to listOf("Optional")))).isEmpty()
        assertThat(lint(code, TestConfig("allowedAnnotations" to listOf("Other")))).hasSize(4)
        assertThat(lint(code)).hasSize(4)
    }

    @Test
    fun `honours the check switches`() {
        val code = """
            fun names(values: Set<Int>?): List<String>? = null
            val tags: List<String>? = null
        """
        assertThat(lint(code, TestConfig("checkParameters" to false)).map { it.entity.location.source.line })
            .containsExactly(1, 2)
        assertThat(lint(code, TestConfig("checkReturnTypes" to false)).map { it.entity.location.source.line })
            .containsExactly(1, 2)
        assertThat(lint(code, TestConfig("checkProperties" to false)).map { it.entity.location.source.line })
            .containsExactly(1, 1)
        assertThat(
            lint(
                code,
                TestConfig("checkParameters" to false, "checkReturnTypes" to false, "checkProperties" to false),
            ),
        ).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        NullableCollectionType(config).compileAndLintWithContext(environment, code.trimIndent())
}
