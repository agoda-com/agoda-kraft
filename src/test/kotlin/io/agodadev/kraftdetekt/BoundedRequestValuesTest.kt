package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import io.gitlab.arturbosch.detekt.test.lintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BoundedRequestValuesTest {
    @Test
    fun `reports collection and date pair on a spring request`() {
        val findings = lint("""
            import java.time.LocalDate
            import org.springframework.web.bind.annotation.RequestBody
            data class Query(val ids: List<String>, val from: LocalDate, val to: LocalDate)
            fun handle(@RequestBody query: Query) = Unit
        """)
        assertThat(findings.map { it.message }).containsExactlyInAnyOrder(
            "AG024: ids has no recognized size limit, so one request can send more items than the service can handle. " +
                "Set @field:Size(max = …) and enable request validation. See https://agoda-com.github.io/agoda-kraft/AG024/",
            "AG024: from/to has no recognized span limit, so one request can trigger a large query. " +
                "Reject ranges longer than the endpoint supports before running the query. See https://agoda-com.github.io/agoda-kraft/AG024/",
        )
        assertThat(findings).hasSize(2)
        assertThat(findings.map { it.entity.location.source.line }).containsOnly(4)
    }

    @Test
    fun `accepts jakarta and javax explicit size targets and span annotations`() {
        assertThat(lint("""
            import java.time.LocalDate
            import org.springframework.web.bind.annotation.ModelAttribute
            import jakarta.validation.constraints.Size
            @Target(AnnotationTarget.PROPERTY, AnnotationTarget.VALUE_PARAMETER)
            annotation class MaxDateSpan
            data class Query(
                @field:Size(max = 500) val ids: List<String>,
                @get:javax.validation.constraints.Size(max = 10) val names: Set<String>,
                @MaxDateSpan val from: LocalDate,
                val to: LocalDate,
            )
            fun handle(@ModelAttribute query: Query) = Unit
        """)).isEmpty()
    }

    @Test
    fun `rejects missing and ineffective size maxima`() {
        val findings = lint("""
            import jakarta.validation.constraints.Size
            import org.springframework.web.bind.annotation.RequestBody
            data class Query(
                @field:Size val a: List<String>,
                @field:Size(max = Int.MAX_VALUE) val b: List<String>,
                @param:Size(max = 10) val c: List<String>,
            )
            fun handle(@RequestBody query: Query) = Unit
        """)
        assertThat(findings.map { it.message }).hasSize(3).anySatisfy {
            assertThat(it).contains("c has no recognized size limit")
        }
    }

    @Test
    fun `checks nested public properties up to three levels and terminates cycles`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody
            class First(val second: Second, val self: First?, private val hidden: List<String>)
            class Second(val third: Third)
            class Third(val items: List<String>, val fourth: Fourth)
            class Fourth(val tooDeep: List<String>)
            fun handle(@RequestBody input: First) = Unit
        """)
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("second.third.items")
    }

    @Test
    fun `does not check classes outside request sites or unrelated receive functions`() {
        assertThat(lint("""
            data class Query(val ids: List<String>)
            fun <T> receive(): T = error("no")
            fun use() = receive<Query>()
        """)).isEmpty()
    }

    @Test
    fun `recognizes ktor nullable and nonnullable receive calls`() {
        val findings = lint("""
            import io.ktor.server.application.ApplicationCall
            import io.ktor.server.request.receive
            import io.ktor.server.request.receiveNullable
            data class Query(val ids: List<String>)
            suspend fun handle(call: ApplicationCall) {
                call.receive<Query>()
                call.receiveNullable<Query>()
            }
        """)
        assertThat(findings).hasSize(2)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(6, 7)
    }

    @Test
    fun `accepts finite span checks but not ordering checks or unrelated validators`() {
        val findings = lint("""
            import java.time.LocalDate
            import java.time.temporal.ChronoUnit
            import org.springframework.web.bind.annotation.RequestBody
            class Bounded(val from: LocalDate, val to: LocalDate)
            class Ordered(val from: LocalDate, val to: LocalDate)
            class Unused(val from: LocalDate, val to: LocalDate)
            class Reversed(val from: LocalDate, val to: LocalDate)
            fun valid(q: Bounded) = ChronoUnit.DAYS.between(q.from, q.to) <= 30
            fun unused(q: Unused) = ChronoUnit.DAYS.between(q.from, q.to) <= 30
            fun handle(@RequestBody a: Bounded, @RequestBody b: Ordered,
                       @RequestBody c: Unused, @RequestBody d: Reversed) {
                require(valid(a))
                require(b.from <= b.to)
                require(ChronoUnit.DAYS.between(d.to, d.from) <= 30)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(10, 11, 11)
        assertThat(findings.map { it.message }).allMatch { it.contains("from/to") }
    }

    @Test
    fun `uses types and validators from other files in the same compilation`() {
        val findings = BoundedRequestValues(Config.empty).lintWithContext(
            KraftTestEnvironment.environment,
            """
                import org.springframework.web.bind.annotation.RequestBody
                fun handle(@RequestBody bounded: Bounded, @RequestBody open: Open) {
                    require(valid(bounded))
                }
            """.trimIndent(),
            """
                import java.time.LocalDate
                import java.time.temporal.ChronoUnit
                class Bounded(val from: LocalDate, val to: LocalDate)
                class Open(val ids: List<String>)
                fun valid(q: Bounded) = ChronoUnit.DAYS.between(q.from, q.to) <= 30
            """.trimIndent(),
        )
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("ids has no recognized size limit")
    }

    @Test
    fun `accepts duration caps and named constants but not bounds hidden in a conditional`() {
        val findings = lint("""
            import java.time.Instant
            import java.time.Duration
            import org.springframework.web.bind.annotation.RequestBody
            const val MAX_DAYS = 30L
            class Query(val from: Instant, val to: Instant)
            fun validate(q: Query) {
                if (Duration.between(q.from, q.to) > Duration.ofDays(MAX_DAYS)) throw IllegalArgumentException()
            }
            fun checkBody(@RequestBody q: Query) { validate(q) }
            fun conditional(@RequestBody q: Query, skip: Boolean) {
                if (!skip) validate(q)
            }
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(10)
    }

    @Test
    fun `recognizes registered spring validation and a bound Jakarta constraint`() {
        val findings = lint("""
            import java.time.LocalDate
            import java.time.temporal.ChronoUnit
            import jakarta.validation.Constraint
            import jakarta.validation.ConstraintValidator
            import jakarta.validation.ConstraintValidatorContext
            import org.springframework.validation.Errors
            import org.springframework.validation.Validator
            import org.springframework.web.bind.WebDataBinder
            import org.springframework.web.bind.annotation.InitBinder
            import org.springframework.web.bind.annotation.RequestBody

            @Target(AnnotationTarget.CLASS)
            @Constraint(validatedBy = [LimitValidator::class])
            annotation class Limit(val message: String = "too long", val groups: Array<kotlin.reflect.KClass<*>> = [],
                val payload: Array<kotlin.reflect.KClass<out jakarta.validation.Payload>> = [])
            @Limit
            class Tagged(val from: LocalDate, val to: LocalDate)
            class Untagged(val from: LocalDate, val to: LocalDate)
            class LimitValidator : ConstraintValidator<Limit, Tagged> {
                override fun isValid(value: Tagged, context: ConstraintValidatorContext) =
                    ChronoUnit.DAYS.between(value.from, value.to) <= 30
            }
            class SpringLimit : Validator {
                override fun supports(clazz: Class<*>) = clazz == Untagged::class.java
                override fun validate(target: Any, errors: Errors) {
                    val q = target as? Untagged ?: return
                    if (ChronoUnit.DAYS.between(q.from, q.to) > 30) errors.reject("tooLong")
                }
            }
            class Controller {
                @InitBinder fun init(binder: WebDataBinder) { binder.addValidators(SpringLimit()) }
                fun spring(@RequestBody q: Untagged) = Unit
                fun jakarta(@RequestBody q: Tagged) = Unit
            }
            fun unregistered(@RequestBody q: Untagged) = Unit
        """)
        assertThat(findings.map { it.entity.location.source.line }).containsExactly(35)
    }

    private fun lint(code: String) = BoundedRequestValues(Config.empty)
        .compileAndLintWithContext(KraftTestEnvironment.environment, code.trimIndent())
}
