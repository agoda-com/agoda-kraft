# Agoda Kraft

Kraft ships opinionated Detekt rules for Kotlin. Keep Detekt rule changes separate from the legacy ktlint integration in `src/main/kotlin/io/agodadev/kraftktlint/`.

## Build and test

Run the Gradle wrapper with JDK 21 from the repository root:

```sh
./gradlew test --tests '*WeakCollectionAssertionTest'  # Example: one rule
./gradlew test                                       # Full suite
```

Run the targeted test while iterating and the full suite before handing off a behavior change. For changes to packaging or shared configuration, use [Development Setup](README.md#development-setup) to stage the artifact locally and verify it in a consumer.

## Add or change a Detekt rule

1. **Identify the rule.** Check [the rule index](doc/index.md) and open PRs before choosing a new AG ID. Keep existing IDs and Detekt config keys stable: consumers use the keys in YAML and `@Suppress`.
2. **Implement and register.** Put the rule in [`src/main/kotlin/io/agodadev/kraftdetekt/`](src/main/kotlin/io/agodadev/kraftdetekt/) and add new rules to [`AgodaKraftDetektExtension.kt`](src/main/kotlin/io/agodadev/kraftdetekt/AgodaKraftDetektExtension.kt). Use resolved symbols or types when the match depends on what a call or type actually refers to. Skip ambiguous matches that the rule cannot justify.
3. **Test what should and should not report.** Add tests under [`src/test/kotlin/io/agodadev/kraftdetekt/`](src/test/kotlin/io/agodadev/kraftdetekt/), including a plausible false positive. For rules that require type resolution, follow `WeakCollectionAssertionTest` and use `compileAndLintWithContext`. Test defaults and changed settings when editing configuration behavior.
4. **Write the finding and guide.** Tell the reader what was found, why it matters, and what to do next. Use [`withRuleGuide`](src/main/kotlin/io/agodadev/kraftdetekt/RuleGuide.kt) for the ID and link rather than formatting them in each rule. Keep detection unchanged in wording-only edits. Add or update `doc/AGxxx.md` with examples, exceptions, and any configuration defaults. List new rules in [the rule index](doc/index.md) and [README](README.md#rules).

## Configuration

When changing rule activation, distinguish the plugin's behavior from a consumer's configuration. Loading the plugin alone does not enable Kraft rules. When adding a rule, explicitly decide whether to enable it in the shared defaults. Where `kraft-defaults.yml` is published alongside the plugin, load the version-matched defaults first and repo overrides second. Keep project-specific values in the consuming repo; for example, AG005 reports nothing until `NoTupleReturnInPublicApi.packages` is set.
