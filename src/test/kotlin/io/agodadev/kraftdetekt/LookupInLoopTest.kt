package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LookupInLoopTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports lookups on an outer list inside for and while loops`() {
        val findings = lint("""
            class Item(val id: Int)

            fun resolve(ids: List<Int>, items: List<Item>) {
                for (id in ids) {
                    items.firstOrNull { it.id == id }
                }
                var index = 0
                while (index < ids.size) {
                    items.first { it.id == ids[index] }
                    items.indexOfFirst { it.id == index }
                    index++
                }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(5, 9, 10)
    }

    @Test
    fun `reports lookups inside the lambda of a loop function`() {
        val findings = lint("""
            class Item(val id: Int)

            fun resolve(ids: List<Int>, items: List<Item>, blocked: Array<Int>) {
                ids.forEach { id -> items.find { it.id == id } }
                ids.map { id -> items.singleOrNull { it.id == id } }
                ids.mapNotNull { blocked.contains(it) }
                ids.filter { it in blocked }
                ids.flatMap { id -> items.filter { it.id == id } + items.firstOrNull { it.id == id } }
                ids.any { id -> items.any { it.id == id } }
                ids.all { id -> items.indexOfFirst { it.id == id } >= 0 }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7, 8, 10)
    }

    @Test
    fun `reports contains and in on a list property and negated in`() {
        val findings = lint("""
            class Registry(private val known: List<String>) {
                fun check(names: List<String>) {
                    for (name in names) {
                        known.contains(name)
                        if (name !in known) println(name)
                        when (name) {
                            in known -> println("known")
                            else -> Unit
                        }
                    }
                }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 7)
    }

    @Test
    fun `reports a lookup whose receiver is a sequence or nullable list`() {
        val findings = lint("""
            fun resolve(ids: List<Int>, all: Sequence<Int>, maybe: List<Int>?) {
                for (id in ids) {
                    all.contains(id)
                    maybe?.contains(id)
                }
            }
        """)

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `does not report lookups outside a loop`() {
        assertThat(lint("""
            class Item(val id: Int)

            fun resolve(id: Int, items: List<Item>): Item? {
                val sorted = items.sortedBy { it.id }
                return sorted.firstOrNull { it.id == id } ?: items.first { it.id == 0 }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report sets and maps`() {
        assertThat(lint("""
            fun resolve(ids: List<Int>, set: Set<Int>, map: Map<Int, String>, hash: HashSet<Int>) {
                for (id in ids) {
                    set.contains(id)
                    if (id in set) println(id)
                    if (id in map) println(id)
                    map.contains(id)
                    hash.contains(id)
                    set.firstOrNull { it == id }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report lookups on the loop variable or a receiver declared inside the loop`() {
        assertThat(lint("""
            class Group(val members: List<Int>)

            fun resolve(groups: List<Group>) {
                for (group in groups) {
                    val members = group.members
                    members.contains(1)
                    1 in members
                }
                groups.forEach { group -> group.members.contains(1) }
                listOf(listOf(1), listOf(2)).forEach { it.contains(1) }
                listOf(listOf(1), listOf(2)).forEach { values -> values.firstOrNull { it == 1 } }
                for ((first, second) in listOf(listOf(1) to listOf(2))) {
                    first.contains(1)
                    second.firstOrNull { it == 2 }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report small literal collections`() {
        assertThat(lint("""
            val ALLOWED = listOf("a", "b", "c")

            fun resolve(names: List<String>) {
                val local = setOf("x", "y")
                val localList = listOf("x", "y")
                for (name in names) {
                    val inside = listOf("a", "b")
                    inside.contains(name)
                    ALLOWED.contains(name)
                    localList.contains(name)
                    listOf("a", "b").contains(name)
                    local.contains(name)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a list that is reassigned inside the loop`() {
        assertThat(lint("""
            fun unique(ids: List<Int>): List<Int> {
                var seen = emptyList<Int>()
                for (id in ids) {
                    if (seen.contains(id)) continue
                    seen = seen + id
                }
                return seen
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report lookups in local functions or non loop lambdas`() {
        assertThat(lint("""
            fun resolve(ids: List<Int>, items: List<Int>) {
                for (id in ids) {
                    fun lookup(value: Int) = items.contains(value)
                }
                ids.sortedBy { items.indexOfFirst { item -> item == it } }
                items.let { it.contains(1) }
                ids.firstOrNull { items.contains(it) }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report first without a predicate or non stdlib lookups`() {
        assertThat(lint("""
            class Index(val values: List<Int>) {
                fun firstOrNull(predicate: (Int) -> Boolean): Int? = values.firstOrNull(predicate)
            }

            fun resolve(ids: List<Int>, items: List<Int>, index: Index) {
                for (id in ids) {
                    items.first()
                    items.firstOrNull()
                    index.firstOrNull { it == id }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `honors configured function names and ignores the iterated expression`() {
        val code = """
            fun resolve(ids: List<Int>, items: List<Int>) {
                for (id in ids) {
                    items.contains(id)
                    items.indexOfFirst { it == id }
                }
            }
        """
        assertThat(lint(code, TestConfig("functionNames" to listOf("indexOfFirst")))).hasSize(1)
        assertThat(lint(code, TestConfig("functionNames" to emptyList<String>()))).isEmpty()
        assertThat(lint("""
            fun resolve(items: List<Int>, other: List<Int>) {
                for (item in items.sortedBy { other.indexOf(it) }) println(item)
                for (item in other) println(item)
            }
        """)).isEmpty()
    }

    @Test
    fun `ignores lookups suppressed for deliberate small collections`() {
        assertThat(lint("""
            @Suppress("LookupInLoop")
            fun resolve(ids: List<Int>, items: List<Int>) {
                for (id in ids) {
                    items.contains(id)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report range membership or a custom contains extension`() {
        assertThat(lint("""
            operator fun List<Int>.contains(text: String): Boolean = text.isNotEmpty()
            fun process(items: List<Int>, range: IntRange, names: List<String>) {
                for (name in names) {
                    println(items.contains(name))
                    println(name in items)
                    println(name.length in range)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not exempt a list literal with a spread argument`() {
        assertThat(lint("""
            fun process(items: Array<String>, names: List<String>) {
                val values = listOf(*items)
                for (name in names) println(values.contains(name))
            }
        """)).hasSize(1)
    }

    @Test
    fun `uses the nearest loop for a collection declared in an outer loop`() {
        val findings = lint("""
            fun search(groups: List<List<String>>, names: List<String>) {
                for (group in groups) {
                    val values = group
                    for (name in names) println(name in values)
                }
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4)
    }

    private fun lint(code: String, config: Config = Config.empty) =
        LookupInLoop(config).compileAndLintWithContext(environment, code.trimIndent())
}
