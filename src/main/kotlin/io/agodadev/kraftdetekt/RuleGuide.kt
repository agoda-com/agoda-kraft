package io.agodadev.kraftdetekt

private const val RULE_GUIDE_BASE_URL = "https://github.com/agoda-com/agoda-kraft/blob/main/doc"

internal fun String.withRuleGuide(guideId: String): String = "$this See: $RULE_GUIDE_BASE_URL/$guideId.md"
