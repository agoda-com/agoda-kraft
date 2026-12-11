package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.lint
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CommentedOutCodeTest {
    @Test
    fun `reports a run of line comments that is code once at its first line`() {
        val findings = lint("""
            fun run(items: List<String>) {
                // val total = items.size
                // println("total: ${'$'}total")
                items.forEach { println(it) }
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().entity.location.source.line).isEqualTo(2)
    }

    @Test
    fun `reports commented-out statements without a space after the slashes`() {
        assertThat(lint("fun run() {\n    //println(\"debug\")\n}")).hasSize(1)
    }

    @Test
    fun `reports a commented-out control flow block`() {
        assertThat(lint("""
            fun run(count: Int) {
                // if (count > 3) {
                //     return
                // }
                println(count)
            }
        """)).hasSize(1)
    }

    @Test
    fun `reports a block comment that is code`() {
        assertThat(lint("""
            fun run() {
                /*
                 * val limit = 10
                 * check(limit > 0)
                 */
            }
        """)).hasSize(1)
    }

    @Test
    fun `reports a commented-out function`() {
        assertThat(lint("""
            // fun helper(value: Int): Int {
            //     return value + 1
            // }
        """)).hasSize(1)
    }

    @Test
    fun `reports separate runs separately`() {
        val findings = lint("""
            fun run() {
                // val a = 1
                println("x")
                // val b = 2
            }
        """)

        assertThat(findings.map { it.entity.location.source.line }).containsExactly(2, 4)
    }

    @Test
    fun `honors minLines`() {
        val code = "fun run() {\n    // val a = 1\n    // val b = 2\n    println()\n}\n" +
            "fun other() {\n    // val c = 3\n}"
        assertThat(lint(code, TestConfig("minLines" to 2))).hasSize(1)
        assertThat(lint(code)).hasSize(2)
    }

    @Test
    fun `does not report prose comments`() {
        assertThat(lint("""
            // Increment the counter.
            // This is a sentence that mentions x = 5 in passing.
            // call init(foo) first
            // increment
            // increment the counter
            // retry
            // Call init(value) before use
            fun run() {
                println()
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report KDoc or kdoc-like block comments`() {
        assertThat(lint("""
            /**
             * Reads the value: val x = compute(1)
             */
            fun read() = 1

            /** val y = compute(2) */
            fun other() = 2
        """)).isEmpty()
    }

    @Test
    fun `does not report markers license headers or urls`() {
        assertThat(lint("""
            // Copyright 2024 Example Corp
            // Licensed under the Apache License, Version 2.0 (the "License");
            //
            // region helpers
            // TODO: remove(x) when val y = 3 is fixed
            // FIXME: val broken = call(1)
            // NOTE: fun moved(a) = a
            // https://example.com/docs?a=b
            // see https://example.com/docs?version=2
            // ----------------------------
            // endregion
            fun run() {
                println()
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report fragments that do not parse and trailing comments`() {
        assertThat(lint("""
            fun run(x: Int) {
                // }
                // else {
                // foo(
                println(x) // val a = 1
                val y = x // y = compute(x)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a prose line mixed into a run`() {
        assertThat(lint("""
            fun run() {
                // Retry once, then give up.
                // val result = attempt()
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report suppressed comments`() {
        assertThat(lint("""
            @Suppress("CommentedOutCode")
            fun run() {
                // val total = 1
            }
        """)).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        CommentedOutCode(config).lint(code.trimIndent())
}
