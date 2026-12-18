package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.test.TestConfig
import io.gitlab.arturbosch.detekt.test.compileAndLintWithContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RepositoryCallInLoopTest {
    private val environment = KraftTestEnvironment.environment

    private val declarations = """
        class User(val id: Int, val name: String)

        interface UserRepository {
            fun find(id: Int): User?
            fun findAll(ids: List<Int>): List<User>
            fun count(): Int
        }

        class PaymentClient {
            fun charge(user: User, amount: Int): Boolean = true
        }

        class UserCache {
            fun find(id: Int): User? = null
        }

    """

    @Test
    fun `reports a repository call using the loop variable in for loops`() {
        val findings = lint("""
            fun load(ids: List<Int>, users: List<User>, repository: UserRepository, client: PaymentClient) {
                for (id in ids) {
                    repository.find(id)
                }
                for (user in users) {
                    client.charge(user, 10)
                }
                for ((index, user) in users.withIndex()) {
                    repository.find(user.id + index)
                }
            }
        """)

        assertThat(findings.map { it.entity.location.source.line })
            .containsExactly(lineOf("repository.find(id)"), lineOf("client.charge"), lineOf("user.id + index"))
    }

    @Test
    fun `reports calls inside the lambda of a loop function including the implicit it`() {
        val findings = lint("""
            fun load(ids: List<Int>, repository: UserRepository) {
                ids.forEach { repository.find(it) }
                ids.map { id -> repository.find(id) }
                ids.mapNotNull { id -> repository.find(id)?.name }
                ids.filter { id -> repository.find(id) != null }
                ids.flatMap { id -> repository.findAll(listOf(id)) }
            }
        """)

        assertThat(findings).hasSize(5)
    }

    @Test
    fun `reports arguments derived from the loop variable and outer loop variables`() {
        val findings = lint("""
            fun load(ids: List<Int>, repository: UserRepository) {
                for (id in ids) {
                    val key = id * 2
                    val shifted = key + 1
                    repository.find(shifted)
                    for (other in ids) {
                        repository.find(id)
                    }
                    repository.find("${'$'}id".length)
                }
            }
        """)

        assertThat(findings).hasSize(3)
    }

    @Test
    fun `reports with a custom pattern and matches the fully qualified name`() {
        val code = """
            fun load(ids: List<Int>, cache: UserCache) {
                for (id in ids) cache.find(id)
            }
        """
        assertThat(lint(code)).isEmpty()
        assertThat(lint(code, TestConfig("typePatterns" to listOf(".*Cache")))).hasSize(1)
        assertThat(lint(code, TestConfig("typePatterns" to listOf("UserCache")))).hasSize(1)
        assertThat(lint(code, TestConfig("typePatterns" to emptyList<String>()))).isEmpty()
    }

    @Test
    fun `does not report calls without the loop variable or outside loops`() {
        assertThat(lint("""
            fun load(ids: List<Int>, repository: UserRepository, client: PaymentClient, user: User) {
                repository.find(1)
                repository.findAll(ids)
                for (id in ids) {
                    repository.find(1)
                    repository.count()
                    client.charge(user, 10)
                }
                ids.forEach { repository.find(42) }
                val loaded = ids.map { it + 1 }
                repository.findAll(loaded)
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report non matching receivers`() {
        assertThat(lint("""
            class Wrapper(val users: List<User>) {
                fun find(id: Int): User? = users.firstOrNull { it.id == id }
            }

            fun load(ids: List<Int>, wrapper: Wrapper, repositories: List<UserRepository>, cache: UserCache) {
                for (id in ids) {
                    wrapper.find(id)
                    cache.find(id)
                    repositories.getOrNull(id)
                    ids.contains(id)
                    println(id)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `does not report result collection or map receivers even if a pattern matches them`() {
        val findings = lint("""
            class UserClient : ArrayList<User>()

            fun load(ids: List<Int>, clients: UserClient, outcome: Result<Int>, byId: Map<Int, User>, array: Array<Int>) {
                for (id in ids) {
                    clients.contains(id)
                    outcome.map { id }
                    byId.getOrDefault(id, null)
                    array.contains(id)
                    ids.indexOf(id)
                }
            }
        """, TestConfig("typePatterns" to listOf(".*")))

        assertThat(findings).isEmpty()
    }

    @Test
    fun `does not report while loops, the iterated expression or local functions`() {
        assertThat(lint("""
            fun load(ids: List<Int>, repository: UserRepository) {
                var next = 0
                while (next < ids.size) {
                    repository.find(ids[next])
                    next++
                }
                for (user in repository.findAll(ids)) println(user)
                for (id in ids) {
                    fun later(value: Int) = repository.find(value)
                }
            }
        """)).isEmpty()
    }

    @Test
    fun `ignores calls suppressed for deliberate single lookups`() {
        assertThat(lint("""
            @Suppress("RepositoryCallInLoop")
            fun load(ids: List<Int>, repository: UserRepository) {
                for (id in ids) repository.find(id)
            }
        """)).isEmpty()
    }

    private var lastCode = ""

    @Test
    fun `names the rule and setting when a configured regex is invalid`() {
        org.assertj.core.api.Assertions.assertThatThrownBy {
            lint("fun run() { println(1) }", TestConfig("typePatterns" to listOf("(")))
        }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("RepositoryCallInLoop")
            .hasMessageContaining("typePatterns")
    }

    private fun lint(code: String, config: Config = Config.empty): List<io.gitlab.arturbosch.detekt.api.Finding> {
        lastCode = (declarations + code.trimIndent()).trimIndent()
        return RepositoryCallInLoop(config).compileAndLintWithContext(environment, lastCode)
    }

    private fun lineOf(snippet: String): Int = lastCode.lines().indexOfFirst { snippet in it } + 1
}
