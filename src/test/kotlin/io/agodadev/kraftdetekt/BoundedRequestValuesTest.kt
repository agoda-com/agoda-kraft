package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BoundedRequestValuesTest {
    private val environment = KraftTestEnvironment.environment

    @Test
    fun `reports an unbounded list on a received type`() {
        val findings = lint("""
            import io.ktor.server.application.ApplicationCall
            import io.ktor.server.request.receive

            data class SearchRequest(val ids: List<Long>)

            suspend fun load(call: ApplicationCall) {
                val request = call.receive<SearchRequest>()
                println(request.ids)
            }
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().issue.id).isEqualTo("BoundedRequestValues")
        assertThat(findings.single().message)
            .contains("ids", "List", "AG024:", "https://agoda-com.github.io/agoda-kraft/AG024/")
    }

    @Test
    fun `ktor receive does not enforce size annotations`() {
        val findings = lint("""
            import io.ktor.server.application.ApplicationCall
            import io.ktor.server.request.receive
            import io.ktor.server.request.receiveNullable
            import jakarta.validation.constraints.Size
            data class SearchRequest(@field:Size(max = 500) val ids: List<Long>)
            suspend fun load(call: ApplicationCall) {
                call.receive<SearchRequest>()
                call.receiveNullable<SearchRequest>()
            }
        """)
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("ids", "Configure Ktor request validation")
    }

    @Test
    fun `does not report a list with Size max`() {
        assertThat(lint("""
            import jakarta.validation.constraints.Size
            import org.springframework.web.bind.annotation.RequestBody

            data class SearchRequest(
                @Size(max = 500) val ids: List<Long>,
                @field:Size(max = 500) val codes: List<String>,
                @get:Size(min = 1, max = 20) val tags: Set<String>,
            )

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()
    }

    @Test
    fun `reports an unbounded from to pair`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            fun search(@RequestBody body: SearchRequest) = Unit
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("'from'", "'to'")
    }

    @Test
    fun `does not report a MaxDateSpan pair`() {
        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            annotation class MaxDateSpan

            @MaxDateSpan
            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()

        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.Instant

            annotation class MaxDateSpan

            data class SearchRequest(
                @field:MaxDateSpan val from: Instant,
                val to: Instant,
            )

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()
    }

    @Test
    fun `does not report a data class that is never a request body`() {
        assertThat(lint("""
            import java.time.LocalDate

            data class Report(
                val ids: List<Long>,
                val from: LocalDate,
                val to: LocalDate,
            )
        """)).isEmpty()
    }

    @Test
    fun `reports RequestBody ModelAttribute and receiveNullable`() {
        val spring = lint("""
            import org.springframework.web.bind.annotation.ModelAttribute
            import org.springframework.web.bind.annotation.RequestBody

            data class Body(val ids: List<Long>)
            data class Query(val tags: MutableList<String>)

            fun search(@RequestBody body: Body, @ModelAttribute query: Query) = Unit
        """)
        assertThat(spring.map { it.message }).anyMatch { "ids" in it }
        assertThat(spring.map { it.message }).anyMatch { "tags" in it }

        val nullable = lint("""
            import io.ktor.server.application.ApplicationCall
            import io.ktor.server.request.receiveNullable

            data class SearchRequest(val ids: List<Long>?)

            suspend fun load(call: ApplicationCall) {
                call.receiveNullable<SearchRequest>()
            }
        """)
        assertThat(nullable).hasSize(1)
        assertThat(nullable.single().message).contains("ids")
    }

    @Test
    fun `does not report a receive that is not Ktor`() {
        assertThat(lint("""
            data class SearchRequest(val ids: List<Long>)

            suspend inline fun <reified T> receive(): T = TODO()

            suspend fun load() {
                receive<SearchRequest>()
            }
        """)).isEmpty()
    }

    @Test
    fun `reports Size min without max and ignores non-public collections`() {
        val findings = lint("""
            import jakarta.validation.constraints.Size
            import org.springframework.web.bind.annotation.RequestBody

            open class SearchRequest(
                @Size(min = 1) val ids: List<Long>,
                private val hidden: List<Long>,
                internal val cached: MutableList<Long>,
            ) {
                protected val tags: List<String> = emptyList()
            }

            fun search(@RequestBody body: SearchRequest) = Unit
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("ids").doesNotContain("hidden", "cached", "tags")
    }

    @Test
    fun `reports a collection at depth 3 and not one nested deeper`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody

            data class Level4(val items: List<String>)
            data class Level3(val level4: Level4, val tags: List<String>)
            data class Level2(val level3: Level3)
            data class Level1(val level2: Level2)
            data class SearchRequest(val level1: Level1)

            fun search(@RequestBody body: SearchRequest) = Unit
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().message)
            .contains("level1.level2.level3.tags")
            .doesNotContain("items")
    }

    @Test
    fun `reports sets arrays and type aliases and ignores maps and iterables`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody

            typealias Ids = List<Long>

            data class SearchRequest(
                val ids: Ids,
                val codes: Set<String>,
                val extra: MutableSet<Int>,
                val flags: BooleanArray,
                val labels: Array<String>,
                val lookup: Map<String, String>,
                val stream: Iterable<Int>,
            )

            fun search(@RequestBody body: SearchRequest) = Unit
        """)

        assertThat(findings.map { it.message }).hasSize(5)
        assertThat(findings.map { it.message }.joinToString("\n"))
            .contains("ids", "codes", "extra", "flags", "labels")
            .doesNotContain("lookup", "stream")
    }

    @Test
    fun `reports start end and suffix date pairs`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.Instant
            import java.time.LocalDateTime
            import java.time.OffsetDateTime

            data class Window(val start: Instant, val end: Instant)
            data class Created(val createdFrom: LocalDateTime, val createdTo: OffsetDateTime)

            fun one(@RequestBody body: Window) = Unit
            fun two(@RequestBody body: Created) = Unit
        """)

        assertThat(findings).hasSize(2)
        assertThat(findings.map { it.message }.joinToString("\n"))
            .contains("'start'", "'end'", "'createdFrom'", "'createdTo'")
    }

    @Test
    fun `a function that compares the properties clears the pair`() {
        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            fun within(request: SearchRequest) = request.from < request.to

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()

        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate) {
                fun within() = from.compareTo(to) <= 0
            }

            fun SearchRequest.span() = from <= to

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()

        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            operator fun LocalDate.minus(other: LocalDate): Long = 0

            fun length(request: SearchRequest) = request.to - request.from

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()
    }

    @Test
    fun `a service method that does not take the request type is invisible`() {
        val findings = lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            class SearchService {
                fun validate(from: LocalDate, to: LocalDate) {
                    if (from > to) error("span")
                }
            }

            fun within(request: SearchRequest): Boolean {
                val start = request.from
                val end = request.to
                return start < end
            }

            fun search(@RequestBody body: SearchRequest) = Unit
        """)

        assertThat(findings).hasSize(1)
        assertThat(findings.single().message).contains("'from'", "'to'")
    }

    @Test
    fun `Duration and ChronoUnit between clear the pair`() {
        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.Duration
            import java.time.Instant
            import java.time.LocalDate
            import java.time.temporal.ChronoUnit

            data class Instants(val from: Instant, val to: Instant)
            data class Dates(val start: LocalDate, val end: LocalDate)

            fun instants(request: Instants) = Duration.between(request.from, request.to).toDays() <= 7

            fun dates(request: Dates) = ChronoUnit.DAYS.between(request.start, request.end) <= 31

            fun one(@RequestBody body: Instants) = Unit
            fun two(@RequestBody body: Dates) = Unit
        """)).isEmpty()
    }

    @Test
    fun `a Spring validator that references the pair clears it`() {
        assertThat(lint("""
            import org.springframework.validation.Errors
            import org.springframework.validation.Validator
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            class SearchValidator : Validator {
                override fun supports(clazz: Class<*>) = SearchRequest::class.java.isAssignableFrom(clazz)

                override fun validate(target: Any, errors: Errors) {
                    val request = target as SearchRequest
                    if (request.from > request.to) errors.rejectValue("from", "span")
                }
            }

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()
    }

    @Test
    fun `a Jakarta constraint on the type clears the pair`() {
        assertThat(lint("""
            import jakarta.validation.Constraint
            import jakarta.validation.ConstraintValidator
            import jakarta.validation.ConstraintValidatorContext
            import jakarta.validation.Payload
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate
            import kotlin.reflect.KClass

            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            class WithinSpanValidator : ConstraintValidator<WithinSpan, SearchRequest> {
                override fun isValid(value: SearchRequest, context: ConstraintValidatorContext): Boolean = true
            }

            @Target(AnnotationTarget.CLASS)
            @Retention(AnnotationRetention.RUNTIME)
            @Constraint(validatedBy = [WithinSpanValidator::class])
            annotation class WithinSpan(
                val message: String = "span",
                val groups: Array<KClass<*>> = [],
                val payload: Array<KClass<out Payload>> = [],
            )

            @WithinSpan
            data class Bounded(val from: LocalDate, val to: LocalDate)

            fun search(@RequestBody body: Bounded) = Unit
        """)).isEmpty()
    }

    @Test
    fun `a span annotation on the request type covers a nested pair`() {
        val open = lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            data class Stay(val from: LocalDate, val to: LocalDate)
            data class SearchRequest(val stay: Stay)

            fun search(@RequestBody body: SearchRequest) = Unit
        """)
        assertThat(open).hasSize(1)
        assertThat(open.single().message).contains("stay.from", "stay.to")

        assertThat(lint("""
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            annotation class MaxDateSpan

            data class Stay(val from: LocalDate, val to: LocalDate)

            @MaxDateSpan
            data class SearchRequest(val stay: Stay)

            fun search(@RequestBody body: SearchRequest) = Unit
        """)).isEmpty()
    }

    @Test
    fun `configured span annotation names replace the default`() {
        val code = """
            import org.springframework.web.bind.annotation.RequestBody
            import java.time.LocalDate

            annotation class DateWindow

            @DateWindow
            data class SearchRequest(val from: LocalDate, val to: LocalDate)

            fun search(@RequestBody body: SearchRequest) = Unit
        """

        assertThat(lint(code)).hasSize(1)
        assertThat(lint(code, TestConfig("maxSpanAnnotationNames" to "DateWindow, MaxDateSpan"))).isEmpty()
    }

    private fun lint(code: String, config: Config = Config.empty) =
        BoundedRequestValues(config).compileAndLintWithContext(environment, code.trimIndent())
}
