package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class WholeValueAssertionTest {
    private val environment = KraftTestEnvironment.environment

    private val model = """
        data class Booking(val id: String, val guest: String, val nights: Int)
        fun find(): Booking? = Booking("b1", "ana", 2)
    """

    @Test
    fun `reports field assertions after a JUnit assertNotNull once per function at the first field assertion`() {
        val findings = lint("""
            import org.junit.jupiter.api.Assertions.assertEquals
            import org.junit.jupiter.api.Assertions.assertNotNull
            $model
            fun test() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking!!.id)
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
                assertEquals(2, booking.nights)
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().issue.id).isEqualTo("WholeValueAssertion")
        assertThat(findings.single().entity.location.source.line).isEqualTo(10)
    }

    @Test
    fun `reports kotlin test assertions including a value returned by assertNotNull`() {
        val findings = lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun test() {
                val booking = assertNotNull(find())
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }

            fun testChecked() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(9, 16)
    }

    @Test
    fun `honors a custom threshold`() {
        val code = """
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun test() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }
        """
        assertThat(lint(code, minFieldAssertions = 3)).isEmpty()
        assertThat(lint(code, minFieldAssertions = 2)).hasSize(1)
    }

    @Test
    fun `does not report fewer assertions than the threshold or repeated assertions on one field`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun test() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
            }

            fun testRepeated() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
                assertEquals("b1", booking.id)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report assertions on different receivers or without assertNotNull first`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun testDifferent() {
                val first = find()
                val second = find()
                assertNotNull(first)
                assertEquals("b1", first!!.id)
                assertEquals("ana", second!!.guest)
            }

            fun testNoNotNull() {
                val booking = find()!!
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }

            fun testBefore() {
                val booking = find()!!
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
                assertNotNull(booking)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report classes without value equality or properties outside the primary constructor`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull

            class PlainBooking(val id: String, val guest: String)
            data class Partial(val id: String) {
                val label: String = "x"
                val code: String = "y"
            }

            fun plain(): PlainBooking? = PlainBooking("b1", "ana")
            fun partial(): Partial? = Partial("b1")

            fun testPlain() {
                val booking = plain()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }

            fun testBodyProperties() {
                val value = partial()
                assertNotNull(value)
                assertEquals("x", value.label)
                assertEquals("y", value.code)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a data class that overrides equals`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull

            data class Booking(val id: String, val guest: String) {
                override fun equals(other: Any?): Boolean = other is Booking && other.id == id
                override fun hashCode(): Int = id.hashCode()
            }

            fun find(): Booking? = Booking("b1", "ana")

            fun test() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.id)
                assertEquals("ana", booking.guest)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a data class that inherits a final equals from a superclass`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull

            abstract class ById(val id: String) {
                final override fun equals(other: Any?): Boolean = other is ById && other.id == id
                final override fun hashCode(): Int = id.hashCode()
            }

            data class Booking(val key: String, val guest: String) : ById(key)

            fun find(): Booking? = Booking("b1", "ana")

            fun test() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking.key)
                assertEquals("ana", booking.guest)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report strings collections primitives or mutable variables`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun testString() {
                val text: String? = "abc"
                assertNotNull(text)
                assertEquals(3, text.length)
                assertEquals(3, text.length)
            }

            fun testList() {
                val items: List<Int>? = listOf(1)
                assertNotNull(items)
                assertEquals(1, items.size)
                assertEquals(0..0, items.indices)
            }

            fun testMap() {
                val map: Map<String, Int>? = mapOf("a" to 1)
                assertNotNull(map)
                assertEquals(1, map.size)
                assertEquals(setOf("a"), map.keys)
            }

            fun testNumber() {
                val n: Long? = 1L
                assertNotNull(n)
                assertEquals(1, n.hashCode())
                assertEquals(1L, n.toLong())
            }

            fun testVar() {
                var booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking!!.id)
                assertEquals("ana", booking.guest)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report calls instead of properties unrelated assertions or lookalike assertion functions`() {
        assertThat(lint("""
            import kotlin.test.assertNotNull
            $model
        
            fun assertEquals(expected: Any?, actual: Any?) = Unit

            fun testLookalike() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking!!.id)
                assertEquals("ana", booking.guest)
            }

            fun testNestedAndMethodCalls() {
                val booking = find()
                assertNotNull(booking)
                kotlin.test.assertEquals("b1", booking!!.id.toString())
                kotlin.test.assertEquals(3, booking.guest.length)
                kotlin.test.assertEquals(booking.id, booking.copy().id)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report assertions in nested lambdas or a suppressed function`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull
            $model
            fun testLambda() {
                val booking = find()
                assertNotNull(booking)
                run {
                    assertEquals("b1", booking!!.id)
                    assertEquals("ana", booking.guest)
                }
            }

            @Suppress("WholeValueAssertion")
            fun testSuppressed() {
                val booking = find()
                assertNotNull(booking)
                assertEquals("b1", booking!!.id)
                assertEquals("ana", booking.guest)
            }
        """)).isEmpty()
    }

    @Test
    fun `ignores tolerance overloads`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull

            data class Reading(val x: Double, val y: Double)
            fun test(reading: Reading?) {
                assertNotNull(reading)
                assertEquals(1.0, reading.x, 0.1)
                assertEquals(2.0, reading.y, 0.1)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not combine assertions across mutation`() {
        assertThat(lint("""
            import kotlin.test.assertEquals
            import kotlin.test.assertNotNull

            data class Booking(var state: String, var version: Int)
            fun test(booking: Booking?) {
                assertNotNull(booking)
                assertEquals("new", booking.state)
                booking.state = "done"
                booking.version++
                assertEquals(1, booking.version)
            }
        """)).isEmpty()
    }

    @Test
    fun `distinguishes JUnit delta overloads from message overloads`() {
        val findings = lint("""
            import org.junit.jupiter.api.Assertions.assertEquals
            import org.junit.jupiter.api.Assertions.assertNotNull

            data class Reading(val x: Double, val y: Double)
            fun approximate(reading: Reading) {
                assertNotNull(reading)
                assertEquals(1.0, reading.x, 0.1)
                assertEquals(2.0, reading.y, 0.1)
            }
            fun exact(reading: Reading) {
                assertNotNull(reading)
                assertEquals(1.0, reading.x, "x coordinate")
                assertEquals(2.0, reading.y, "y coordinate")
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(12)
    }

    private fun lint(code: String, minFieldAssertions: Int? = null) =
        WholeValueAssertion(
            if (minFieldAssertions == null) Config.empty else TestConfig("minFieldAssertions" to minFieldAssertions),
        ).compileAndLintWithContext(environment, code.trimIndent())
}
