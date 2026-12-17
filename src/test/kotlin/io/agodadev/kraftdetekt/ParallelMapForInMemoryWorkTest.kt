package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ParallelMapForInMemoryWorkTest {
    private val environment = KraftTestEnvironment.environment

    private val helpers = """
        private suspend fun <T, R> List<T>.parallelMap(transform: suspend (T) -> R): List<R> = map { transform(it) }
        private fun <T, R> List<T>.pmap(transform: (T) -> R): List<R> = map(transform)
        private fun <T, R> List<T>.parallelFlatMap(transform: (T) -> R): List<R> = map(transform)
        private suspend fun load(id: Int): String = id.toString()
    """

    @Test
    fun `reports helpers whose lambda only does in memory work`() {
        val findings = lint("""
            $helpers

            suspend fun compute(ids: List<Int>) {
                ids.parallelMap { it * 2 }
                ids.pmap { id -> "item-" + id.toString().uppercase() }
                ids.pmap(fun(id: Int) = id + 1)
                ids.pmap({ id -> id.toString() })
            }
        """)

        assertThat(findings).hasSize(3)
        assertThat(findings.first().issue.id).isEqualTo("ParallelMapForInMemoryWork")
        assertThat(findings.first().message).contains("can cost more than the work itself", "collection size and per-item cost")
            .doesNotContain("plain map")
    }

    @Test
    fun `does not report a lambda that calls a suspend function`() {
        assertThat(lint("""
            $helpers

            suspend fun compute(ids: List<Int>) {
                ids.parallelMap { load(it) }
                ids.parallelMap { id -> load(id).length }
                ids.parallelMap { id -> listOf(id).map { load(it) } }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a lambda that calls a blocking JDK API`() {
        assertThat(lint("""
            import java.io.File
            import java.net.URL
            import java.nio.file.Files
            import java.nio.file.Paths

            $helpers

            fun compute(names: List<String>) {
                names.pmap { File(it).readText() }
                names.pmap { Files.readAllBytes(Paths.get(it)) }
                names.pmap { URL(it).openStream() }
                names.pmap { Thread.sleep(10); it }
                names.pmap { java.io.FileReader(it).use { reader -> reader.read() } }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report names that are not configured`() {
        assertThat(lint("""
            $helpers

            fun compute(ids: List<Int>) {
                ids.parallelFlatMap { it * 2 }
                ids.map { it * 2 }
            }
        """)).isEmpty()
    }

    @Test
    fun `honors configured names including an empty list`() {
        val code = """
            $helpers

            fun compute(ids: List<Int>) {
                ids.parallelFlatMap { it * 2 }
                ids.pmap { it * 2 }
            }
        """
        assertThat(lint(code, listOf("parallelFlatMap"))).hasSize(1)
        assertThat(lint(code, emptyList())).isEmpty()
    }

    @Test
    fun `does not report a lookalike that is not a lambda call or has unresolved calls`() {
        assertThat(lint("""
            $helpers

            private fun double(id: Int) = id * 2

            fun compute(ids: List<Int>, transform: (Int) -> Int) {
                ids.pmap(transform)
                ids.pmap(::double)
                ids.pmap { missingFunction(it) }
                ids.pmap { }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a suppressed call`() {
        assertThat(lint("""
            $helpers

            @Suppress("ParallelMapForInMemoryWork")
            fun compute(ids: List<Int>) = ids.pmap { it * 2 }
        """)).isEmpty()
    }

    @Test
    fun `does not assume project calls or property getters are in memory`() {
        val code = """
            $helpers

            class Repo {
                fun find(id: Int): String = id.toString()
                val result: Int get() { Thread.sleep(10); return 1 }
            }

            fun compute(ids: List<Int>, repo: Repo, transform: (Int) -> Int) {
                ids.pmap { repo.find(it) }
                ids.pmap { repo.result }
                ids.pmap { transform(it) }
                ids.pmap { it * 2 }
            }
        """

        val line = code.trimIndent().lines().indexOfFirst { "it * 2" in it } + 1
        assertThat(lint(code).map { it.entity.location.source.line }).containsExactly(line)
    }

    private fun lint(code: String, functionNames: List<String>? = null) =
        ParallelMapForInMemoryWork(
            if (functionNames == null) Config.empty else TestConfig("functionNames" to functionNames),
        ).compileAndLintWithContext(environment, code.trimIndent())
}
