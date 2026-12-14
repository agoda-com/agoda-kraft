package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TrivialForwardingHelperTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports private helpers that only forward all parameters in order`() {
        val findings = lint("""
            private fun parse(input: String): Int = input.length

            private fun mapValue(input: String): Int = parse(input)
            private fun mapBlock(input: String): Int {
                return parse(input)
            }
            private fun join(left: String, right: String): String = Joiner.join(left, right)

            fun use() {
                mapValue("a")
                mapBlock("b")
                join("a", "b")
                parse("c")
            }

            object Joiner {
                fun join(left: String, right: String) = left + right
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(3, 4, 7)
        assertThat(findings.first().message).contains("'mapValue'").contains("'parse'")
    }

    @Test
    fun `reports a private member forwarding to a receiver and a constructor`() {
        val findings = lint("""
            class Service(private val client: Client) {
                private fun fetch(id: String): String = client.load(id)
                private fun build(id: String): Box = Box(id)
                fun run() = fetch("a") + build("b")
            }
            class Client { fun load(id: String) = id }
            class Box(val id: String)
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 3)
    }

    @Test
    fun `does not report a helper that is reused`() {
        assertThat(lint("""
            private fun parse(input: String): Int = input.length
            private fun mapValue(input: String): Int = parse(input)

            fun use() = mapValue("a") + mapValue("b")
            fun other(values: List<String>) = values.map(::mapValue)
        """)).isEmpty()
    }

    @Test
    fun `does not report extra reordered or transformed arguments`() {
        assertThat(lint("""
            private fun parse(input: String, radix: Int = 10): Int = input.toInt(radix)
            private fun extra(input: String): Int = parse(input, 16)
            private fun reordered(a: String, b: Int): Int = parse2(b, a)
            private fun parse2(b: Int, a: String): Int = b + a.length
            private fun transformed(input: String): Int = parse(input.trim())
            private fun fewer(a: String, b: Int): Int = parse(a)
            private fun named(input: String): Int = parse(input = input)
            private fun typed(input: String): Int = parse<Int>(input)
            private fun wrapped(input: String): Int = parse(input) + 1
            private fun twoStatements(input: String): Int {
                println(input)
                return parse(input)
            }
            fun use() = extra("a") + reordered("a", 1) + transformed("a") + fewer("a", 1) + named("a") +
                typed("a") + wrapped("a") + twoStatements("a")
        """)).isEmpty()
    }

    @Test
    fun `does not report public internal or protected functions`() {
        assertThat(lint("""
            fun parse(input: String): Int = input.length
            fun publicHelper(input: String): Int = parse(input)
            internal fun internalHelper(input: String): Int = parse(input)
            open class Base {
                protected fun protectedHelper(input: String): Int = parse(input)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report extensions generics defaults overrides or special modifiers`() {
        assertThat(lint("""
            fun parse(input: String): Int = input.length
            private fun String.ext(radix: Int): Int = parse2(radix)
            private fun parse2(radix: Int): Int = radix
            private fun <T> generic(input: T): Int = id(input)
            private fun <T> id(input: T): Int = 0
            private fun withDefault(input: String = "a"): Int = parse(input)
            private inline fun inlined(input: String): Int = parse(input)
            private suspend fun suspending(input: String): Int = parse(input)
            private infix fun infixed(input: String): Int = parse(input)
            private operator fun String.plus(input: Int): Int = parse2(input)
            @Deprecated("x")
            private fun annotated(input: String): Int = parse(input)
            private fun spread(vararg inputs: String): Int = count(*inputs)
            private fun count(vararg inputs: String): Int = inputs.size
            private fun recursive(input: String): Int = recursive(input)
            private fun noParameters(): Int = parse("a")
            private fun viaCall(input: String): Int = factory().parse3(input)
            private fun factory() = Parser()
            private fun usesParameterAsReceiver(input: String): Int = input.compareTo(input)
            private fun safeCall(parser: Parser?, input: String): Int? = parser?.parse3(input)
        """)).isEmpty()
    }

    @Test
    fun `does not report when inlining could select a different overload`() {
        assertThat(lint("""
            fun target(value: Any): String = "any"
            fun target(value: String): String = "string"

            private fun wrap(value: Any): String = target(value)

            fun use() = wrap("a")
        """)).isEmpty()
    }

    @Test
    fun `does not report a member whose target is overloaded or a constructor with several overloads`() {
        assertThat(lint("""
            class Service(private val client: Client) {
                private fun fetch(id: Any): String = client.load(id)
                private fun build(id: Any): Box = Box(id)
                fun run() = fetch("a") + build("b")
            }
            class Client {
                fun load(id: Any) = "any"
                fun load(id: String) = "string"
            }
            class Box(val id: Any) {
                constructor(id: String) : this(id as Any)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report generic targets whose type arguments come from the wrapper return type`() {
        assertThat(lint("""
            @Suppress("UNCHECKED_CAST")
            fun <T> target(value: Any): T = value as T

            private fun wrap(value: Any): String = target(value)

            class Box<T>(val value: Any)
            private fun box(value: Any): Box<String> = Box(value)

            fun use() = wrap("a") + box("b").value
        """)).isEmpty()
    }

    @Test
    fun `does not report a public override that forwards to a private function`() {
        assertThat(lint("""
            interface Mapper { fun map(input: String): Int }
            class Impl : Mapper {
                override fun map(input: String): Int = parse(input)
                private fun parse(input: String): Int = input.length
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a wrapper that widens the return type`() {
        assertThat(lint("""
            fun target(value: Any): String = value.toString()
            private fun wrap(value: Any): Any = target(value)
            fun consume(value: Any): String = "any"
            fun consume(value: String): String = "string"
            fun result(): String = consume(wrap("a"))
        """)).isEmpty()
    }

    private fun lint(code: String) = TrivialForwardingHelper(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
