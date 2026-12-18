package io.agodadev.kraftdetekt

/** Rule guides are published from `doc/` to GitHub Pages by `.github/workflows/pages.yml`. */
internal const val RULE_GUIDE_BASE_URL = "https://agoda-com.github.io/agoda-kraft"

internal fun ruleGuideUrl(guideId: String): String = "$RULE_GUIDE_BASE_URL/$guideId/"

internal fun String.withRuleGuide(guideId: String): String = "$guideId: $this See ${ruleGuideUrl(guideId)}"
