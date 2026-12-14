package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DecimalToDoubleToStringTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports a BigDecimal converted to double or float and rendered`() {
        val findings = lint("""
            import java.math.BigDecimal

            fun render(price: BigDecimal): List<String> = listOf(
                price.toDouble().toString(),
                price.toFloat().toString(),
                (price.toDouble()).toString(),
                price.multiply(price).toDouble().toString(),
            )
        """)

        assertThat(findings).hasSize(4)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(4, 5, 6, 7)
        assertThat(findings.first().issue.id).isEqualTo("DecimalToDoubleToString")
        assertThat(findings.map { it.message }).containsExactlyElementsOf(
            listOf("toDouble", "toFloat", "toDouble", "toDouble").map { conversion ->
                "AG009: Calling $conversion() on a BigDecimal before toString() can round the value, so the resulting text may differ from the original decimal. Use toPlainString() or format the BigDecimal directly. see https://github.com/agoda-com/agoda-kraft/blob/main/doc/AG009.md"
            },
        )
    }

    @Test
    fun `reports a BigDecimal imported under an alias`() {
        assertThat(lint("""
            import java.math.BigDecimal as Money

            fun render(price: Money) = price.toDouble().toString()
        """)).hasSize(1)
    }

    @Test
    fun `does not report other numeric receivers`() {
        assertThat(lint("""
            import java.math.BigInteger

            fun render(i: Int, l: Long, d: Double, f: Float, big: BigInteger) = listOf(
                i.toDouble().toString(),
                l.toDouble().toString(),
                d.toDouble().toString(),
                f.toFloat().toString(),
                big.toDouble().toString(),
            )
        """)).isEmpty()
    }

    @Test
    fun `does not report a lookalike BigDecimal from another package`() {
        assertThat(lint("""
            package example

            class BigDecimal {
                fun toDouble(): Double = 1.0
            }

            fun render(value: BigDecimal) = value.toDouble().toString()
        """)).isEmpty()
    }

    @Test
    fun `does not report conversions used for arithmetic or the decimal formatter`() {
        assertThat(lint("""
            import java.math.BigDecimal

            fun render(price: BigDecimal): List<String> {
                val ratio = price.toDouble() * 2
                val asDouble = price.toDouble()
                return listOf(
                    ratio.toString(),
                    asDouble.toString(),
                    price.toPlainString(),
                    price.toString(),
                    price.toDouble().toInt().toString(),
                    price.toDouble().toBigDecimal().toString(),
                )
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a custom toString with arguments or a safe call chain`() {
        assertThat(lint("""
            import java.math.BigDecimal

            fun Double.toString(prefix: String) = prefix + this

            fun render(price: BigDecimal, maybe: BigDecimal?) = listOf(
                price.toDouble().toString("$"),
                maybe?.toDouble()?.toString(),
            )
        """)).isEmpty()
    }

    private fun lint(code: String) =
        DecimalToDoubleToString(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
