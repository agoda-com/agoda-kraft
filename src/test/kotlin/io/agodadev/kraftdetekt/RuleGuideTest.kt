package io.agodadev.kraftdetekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.Rule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

class RuleGuideTest {
    private val rules = AgodaKraftDetektExtension().instance(Config.empty).rules.filterIsInstance<Rule>()

    @Test
    fun `every rule description ends with its published guide`() {
        val pattern = Regex("""^(AG\d{3}): .+ See https://agoda-com\.github\.io/agoda-kraft/\1/$""")
        rules.forEach { rule ->
            assertThat(rule.issue.description).describedAs(rule.ruleId).matches(pattern.toPattern())
        }
    }

    @Test
    fun `every linked guide has a page in the Pages source`() {
        rules.forEach { rule ->
            val guideId = rule.issue.description.substringBefore(':')
            assertThat(File("doc/$guideId.md")).describedAs(rule.ruleId).exists()
        }
    }

    @Test
    fun `finding messages put the guide id first and the published guide last`() {
        assertThat("The problem, so the consequence. The fix.".withRuleGuide("AG042"))
            .isEqualTo("AG042: The problem, so the consequence. The fix. See https://agoda-com.github.io/agoda-kraft/AG042/")
    }
}
