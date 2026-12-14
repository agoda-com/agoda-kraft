package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RepeatedParameterGroupTest {
    @Test
    fun `reports the second and later functions declaring the same group`() {
        val findings = lint("""
            fun search(query: String, page: Int, size: Int, sort: String) = Unit
            fun count(query: String, page: Int, size: Int) = Unit
            class Service {
                fun export(owner: String, query: String, page: Int, size: Int) = Unit
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 4)
        assertThat(findings.first().message).contains("query, page, size").contains("'search'")
    }

    @Test
    fun `reports each function once even if several windows overlap`() {
        val findings = lint("""
            fun first(a: Int, b: Int, c: Int, d: Int, e: Int) = Unit
            fun second(a: Int, b: Int, c: Int, d: Int, e: Int) = Unit
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("a, b, c, d, e")
    }

    @Test
    fun `normalizes whitespace in type text and distinguishes nullability and vararg`() {
        assertThat(lint("""
            fun a(id: Map<String,  Int>, name: String, flag: Boolean) = Unit
            fun b(id: Map<String, Int>, name: String, flag: Boolean) = Unit
        """)).hasSize(1)
        assertThat(lint("""
            fun a(id: String, name: String, flag: Boolean) = Unit
            fun b(id: String?, name: String, flag: Boolean) = Unit
            fun c(id: String, name: String, vararg flag: Boolean) = Unit
        """)).isEmpty()
    }

    @Test
    fun `ignores default values and visibility`() {
        assertThat(lint("""
            fun a(id: Int, name: String, flag: Boolean = true) = Unit
            private fun b(id: Int, name: String, flag: Boolean) = Unit
        """)).hasSize(1)
    }

    @Test
    fun `does not report overrides or overloads of one function`() {
        assertThat(lint("""
            interface Source {
                fun load(id: Int, name: String, flag: Boolean)
            }
            class Impl : Source {
                override fun load(id: Int, name: String, flag: Boolean) = Unit
            }
            fun find(key: Long, label: String, enabled: Boolean) = Unit
            fun find(key: Long, label: String, enabled: Boolean, extra: Int) = Unit
        """)).isEmpty()
    }

    @Test
    fun `does not report short groups different names or a different order`() {
        assertThat(lint("""
            fun a(id: Int, name: String) = Unit
            fun b(id: Int, name: String) = Unit
            fun c(left: Int, name: String, flag: Boolean) = Unit
            fun d(identifier: Int, name: String, flag: Boolean) = Unit
            fun e(flag: Boolean, name: String, left: Int) = Unit
            fun f(left: Int, other: String, flag: Boolean) = Unit
            val lambda = { id: Int, name: String, flag: Boolean -> id }
        """)).isEmpty()
    }

    @Test
    fun `does not report groups split by another parameter`() {
        assertThat(lint("""
            fun a(id: Int, name: String, flag: Boolean) = Unit
            fun b(id: Int, name: String, extra: Long, flag: Boolean) = Unit
        """)).isEmpty()
    }

    @Test
    fun `honors minParameters and minOccurrences`() {
        val code = """
            fun a(id: Int, name: String) = Unit
            fun b(id: Int, name: String) = Unit
            fun c(id: Int, name: String) = Unit
        """
        assertThat(lint(code, TestConfig("minParameters" to 2))).hasSize(2)
        assertThat(lint(code, TestConfig("minParameters" to 2, "minOccurrences" to 3))).hasSize(2)
        assertThat(lint(code, TestConfig("minParameters" to 2, "minOccurrences" to 4))).isEmpty()
        assertThat(lint(code)).isEmpty()
    }

    @Test
    fun `ignores functions suppressed for a deliberate repetition`() {
        assertThat(lint("""
            fun a(id: Int, name: String, flag: Boolean) = Unit
            @Suppress("RepeatedParameterGroup")
            fun b(id: Int, name: String, flag: Boolean) = Unit
        """)).isEmpty()
    }

    @Test
    fun `does not attribute disjoint groups to one function`() {
        val findings = lint("""
            fun first(a: Int, b: Int, c: Int) = Unit
            fun second(x: Int, y: Int, z: Int) = Unit
            fun combined(a: Int, b: Int, c: Int, separator: Boolean, x: Int, y: Int, z: Int) = Unit
        """)
        assertThat(findings.single().message).contains("'combined'", "repeated parameter groups")
            .doesNotContain("declared by 'first'")
    }

    private fun lint(code: String, config: Config = Config.empty) = RepeatedParameterGroup(config).lint(code.trimIndent())
}
