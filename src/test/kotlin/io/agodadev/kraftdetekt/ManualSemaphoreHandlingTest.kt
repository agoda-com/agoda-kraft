package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ManualSemaphoreHandlingTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports acquire followed by try finally release on the same semaphore`() {
        val findings = lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun test(semaphore: Semaphore) {
                semaphore.acquire()
                try {
                    work()
                } finally {
                    semaphore.release()
                }
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().issue.id).isEqualTo("ManualSemaphoreHandling")
        assertThat(findings.single().entity.location.source.line).isEqualTo(6)
    }

    @Test
    fun `reports properties this qualified receivers and extra finally statements`() {
        val findings = lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            class Gate(private val permits: Semaphore) {
                suspend fun first() {
                    permits.acquire()
                    try {
                        work()
                    } finally {
                        this.permits.release()
                    }
                }

                suspend fun second() {
                    this.permits.acquire()
                    println("acquired")
                    try {
                        work()
                    } catch (e: IllegalStateException) {
                        println("failed")
                    } finally {
                        println("done")
                        permits.release()
                    }
                }
            }
        """)

        assertThat(findings).hasSize(2)
    }

    @Test
    fun `does not report acquire without a release in finally`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun handOff(semaphore: Semaphore) {
                semaphore.acquire()
                work()
            }

            suspend fun releasedElsewhere(semaphore: Semaphore) {
                semaphore.acquire()
                try {
                    work()
                } catch (e: IllegalStateException) {
                    semaphore.release()
                }
            }

            suspend fun releasedAfter(semaphore: Semaphore) {
                semaphore.acquire()
                try {
                    work()
                } finally {
                    println("done")
                }
                semaphore.release()
            }

            suspend fun acquiredInsideTry(semaphore: Semaphore) {
                try {
                    semaphore.acquire()
                    work()
                } finally {
                    semaphore.release()
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report a different semaphore or an unstable receiver`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            fun pick(): Semaphore = Semaphore(1)

            suspend fun different(first: Semaphore, second: Semaphore) {
                first.acquire()
                try {
                    work()
                } finally {
                    second.release()
                }
            }

            suspend fun fromCalls() {
                pick().acquire()
                try {
                    work()
                } finally {
                    pick().release()
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `reports implicit receivers inside a with scope`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun test(semaphore: Semaphore) {
                with(semaphore) {
                    acquire()
                    try {
                        work()
                    } finally {
                        release()
                    }
                }
            }
        """)).hasSize(1)
    }

    @Test
    fun `does not pair an implicit inner receiver with a release on an outer scope receiver`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun test(outer: Semaphore, inner: Semaphore) {
                with(outer) outerScope@{
                    with(inner) {
                        acquire()
                        try {
                            work()
                        } finally {
                            this@outerScope.release()
                        }
                    }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not pair an implicit receiver release with a different explicit semaphore`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun test(outer: Semaphore, inner: Semaphore) {
                with(inner) {
                    acquire()
                    try {
                        work()
                    } finally {
                        outer.release()
                    }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report safe calls because withPermit would skip the body for a null semaphore`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun acquireSafe(gate: Semaphore?) {
                gate?.acquire()
                try {
                    work()
                } finally {
                    gate?.release()
                }
            }

            suspend fun releaseSafe(gate: Semaphore) {
                gate.acquire()
                try {
                    work()
                } finally {
                    (gate as Semaphore?)?.release()
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report receivers that can change between acquire and release`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun reassigned(first: Semaphore, second: Semaphore) {
                var gate = first
                gate.acquire()
                try {
                    gate = second
                } finally {
                    gate.release()
                }
            }

            class Holder(var current: Semaphore, open val computed: Semaphore) {
                val custom: Semaphore get() = current

                suspend fun mutableProperty() {
                    current.acquire()
                    try {
                        work()
                    } finally {
                        current.release()
                    }
                }

                suspend fun customGetter() {
                    custom.acquire()
                    try {
                        work()
                    } finally {
                        custom.release()
                    }
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `reports only the acquire that precedes the try when the semaphore is acquired repeatedly`() {
        val findings = lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            suspend fun test(gate: Semaphore) {
                gate.acquire()
                gate.acquire()
                try {
                    work()
                } finally {
                    gate.release()
                }
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().entity.location.source.line).isEqualTo(7)
    }

    @Test
    fun `does not report withPermit tryAcquire or the Java semaphore`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore
            import kotlinx.coroutines.sync.withPermit

            suspend fun work() = Unit

            suspend fun permit(semaphore: Semaphore) {
                semaphore.withPermit { work() }
            }

            suspend fun attempt(semaphore: Semaphore) {
                if (semaphore.tryAcquire()) {
                    try {
                        work()
                    } finally {
                        semaphore.release()
                    }
                }
            }

            fun blocking(semaphore: java.util.concurrent.Semaphore) {
                semaphore.acquire()
                try {
                    println("work")
                } finally {
                    semaphore.release()
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report an acquire function from another type or suppressed code`() {
        assertThat(lint("""
            import kotlinx.coroutines.sync.Semaphore

            suspend fun work() = Unit

            class Lookalike {
                suspend fun acquire() = Unit
                fun release() = Unit
            }

            suspend fun other(lookalike: Lookalike) {
                lookalike.acquire()
                try {
                    work()
                } finally {
                    lookalike.release()
                }
            }

            @Suppress("ManualSemaphoreHandling")
            suspend fun suppressed(semaphore: Semaphore) {
                semaphore.acquire()
                try {
                    work()
                } finally {
                    semaphore.release()
                }
            }
        """)).isEmpty()
    }

    private fun lint(code: String) =
        ManualSemaphoreHandling(Config.empty).compileAndLintWithContext(environment, code.trimIndent())
}
