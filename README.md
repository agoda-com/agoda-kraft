# Agoda Kraft

Welcome to Agoda Kraft, where we kraftily craft Kotlin code quality tools! 🛠️

## What is Agoda Kraft?

Agoda Kraft provides custom [Detekt](https://detekt.dev/) rules for Kotlin. Keep ktlint separate for formatting; Kraft does not register a ktlint ruleset.

## Rules

- [`IgnoredReturnValueRule` (AG001)](doc/AG001.md): opt-in check for discarded function results. Supports `@CanIgnoreReturnValue`; use either AG001 or Detekt's built-in `IgnoredReturnValue`, not both.
- [`ManualExceptionAssertion` (AG002)](doc/AG002.md): opt-in check for a manual `try`/`catch` exception assertion in tests.
- [`RedundantTypeQualification` (AG003)](doc/AG003.md): opt-in check for package qualifiers on already-imported types in top-level signatures.
- [`LogCaughtExceptionWithCause` (AG004)](doc/AG004.md): opt-in check for SLF4J warnings and errors that log a caught exception's message without passing a throwable.
- [`NoTupleReturnInPublicApi` (AG005)](doc/AG005.md): opt-in check for `Pair` and `Triple` return types in selected public APIs.
- [`WeakCollectionAssertion` (AG006)](doc/AG006.md): opt-in check for test assertions that only check a collection is empty or non-empty, or contains a fragment of its joined text.
- [`InterpolatedLogMessage` (AG007)](doc/AG007.md): opt-in check for SLF4J messages built with string templates or concatenation instead of `{}` placeholders.
- [`ManualSemaphoreHandling` (AG008)](doc/AG008.md): opt-in check for `Semaphore.acquire()` with a manual `try`/`finally` `release()` instead of `withPermit`.
- [`DecimalToDoubleToString` (AG009)](doc/AG009.md): opt-in check for `BigDecimal.toDouble().toString()` (and `toFloat()`).
- [`WholeValueAssertion` (AG010)](doc/AG010.md): opt-in check for tests that assert several fields of one value instead of the whole value.
- [`LookupInLoop` (AG011)](doc/AG011.md): heuristic opt-in check for linear lookups on an outer collection inside a loop.
- [`RepositoryCallInLoop` (AG012)](doc/AG012.md): heuristic opt-in check for repository/client calls made once per loop iteration.
- [`ParallelMapForInMemoryWork` (AG013)](doc/AG013.md): opt-in check for configured parallel-map helpers whose lambda does only in-memory work.
- [`NullableCollectionType` (AG014)](doc/AG014.md): heuristic opt-in check for nullable standard collection types in signatures and properties.
- [`TrivialForwardingHelper` (AG015)](doc/AG015.md): heuristic opt-in check for private helpers that only forward their parameters to one call.
- [`RedundantReturnVariable` (AG016)](doc/AG016.md): opt-in check for a local `val` that is returned immediately.
- [`CommentedOutCode` (AG017)](doc/AG017.md): heuristic opt-in check for commented-out Kotlin code.
- [`HardcodedOperationalValue` (AG018)](doc/AG018.md): heuristic opt-in check for hardcoded URLs and named timeout/retry-style integer arguments.
- [`RepeatedParameterGroup` (AG019)](doc/AG019.md): heuristic opt-in check for the same group of parameters repeated across functions in a file.
- [`PrivateFileLocalExtension` (AG020)](doc/AG020.md): heuristic opt-in check for a private top-level extension used once in its file.
- [`SecretsInLogs` (AG021)](doc/AG021.md): opt-in check for a secret or a whole request written to a log or logging context.
- [`ConstantTimeSecretComparison` (AG022)](doc/AG022.md): opt-in check for a non-constant-time comparison of a secret, MAC, or signature.
- [`SpoofableRequestHeaders` (AG023)](doc/AG023.md): opt-in check for a trust or skip decision that reads a client-supplied header such as X-Forwarded-For.
- [`BoundedRequestValues` (AG024)](doc/AG024.md): heuristic opt-in check for an unbounded collection or date range on a type received as a request body.

Rules marked heuristic cannot see the whole program (sizes, intent, other files), so expect some false positives and false negatives. Run them in a non-blocking mode first and review the findings before enforcing them. Each rule's document lists what it deliberately does not flag.

Each finding says what is wrong, why it matters, and what to change, then links to the rule's guide on [GitHub Pages](https://agoda-com.github.io/agoda-kraft/), for example `AG018: ... See https://agoda-com.github.io/agoda-kraft/AG018/`. The guides are built from `doc/` by the `Rule guides` workflow when `doc/` changes on `main`. Keep the `doc/AGxxx.md` file names stable, because published findings link to them.

## Getting Started

### Prerequisites

- **Build Kraft:** Use JDK 21 and the Gradle 8.14.9 wrapper. Kraft compiles with Kotlin 2.0.21 to match the Detekt 1.23.8 compiler and API.
- **Run Kraft:** Detekt **1.23.8** on **Java 21 or newer**. Java 21 is required to load Kraft, not as the JVM target of the code it analyzes. The Kotlin version used to compile the analyzed service is separate from Detekt's internal compiler. The generated service compatibility check used Kotlin **2.3.20**, Gradle **9.6.1**, and JDK **21**. This does not imply Detekt 1.x supports every Kotlin 2.3 language feature.

### Installation

Apply the [Detekt 1.23.8 Gradle plugin](https://detekt.dev/docs/1.23.8/gettingstarted/gradle/) to the JVM project and add Kraft to its `detektPlugins` configuration. If your build conventions already supply Detekt, apply it without redeclaring a plugin version.

```kotlin
dependencies {
    detektPlugins("io.agodadev:agoda-kraft:<published-version>")
}
```

### Shared Kraft defaults

Starting with the release that adds [`kraft-defaults.yml`](kraft-defaults.yml), Kraft publishes it alongside the plugin as `io.agodadev:agoda-kraft:<version>:defaults@yml`. Loading it is optional: adding the plugin alone does not enable the rules. Use the same version for the plugin and its defaults.

In a Gradle project that applies Detekt, resolve the defaults and load your repo config last so it takes precedence:

```kotlin
val kraftVersion = "<published-version>"
val kraftDefaults by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    detektPlugins("io.agodadev:agoda-kraft:$kraftVersion")
    kraftDefaults("io.agodadev:agoda-kraft:$kraftVersion:defaults@yml")
}

detekt {
    config.setFrom(kraftDefaults, rootProject.file("config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
}
```

Use this in place of the plugin-only setup above. Keep `config/detekt/detekt.yml` as `{}` if you don't need overrides, or list just the settings you want to change:

```yaml
agoda-kraft:
  HardcodedOperationalValue:
    severity: error
  IgnoredReturnValueRule:
    active: false
```

The shared config enables every Kraft rule, including AG001, and disables Detekt's built-in `IgnoredReturnValue` to avoid duplicate warnings. To use Detekt's version instead, disable `agoda-kraft.IgnoredReturnValueRule` and set `potential-bugs.IgnoredReturnValue.active: true` in your repo config. AG005 checks only packages you list under `NoTupleReturnInPublicApi.packages`.

### Manual rule selection

If you don't load the shared config, enable the rules you want in your repo's Detekt YAML. The example below opts into `ManualExceptionAssertion` (AG002) and `RedundantTypeQualification` (AG003); set them to `active: false` if you don’t want them. The `includes` and `excludes` entries are example path filters, not defaults.

```yaml
agoda-kraft:
  active: true
  IgnoredReturnValueRule:
    active: false
  ManualExceptionAssertion:
    active: true
    includes: ['**/src/test/**']
  RedundantTypeQualification:
    active: true
  LogCaughtExceptionWithCause:
    active: false  # Opt in after reviewing the logging policy.
  NoTupleReturnInPublicApi:
    active: false  # Opt in after replacing the package name below.
    packages: ['com.example.api']
    includes: ['**/src/main/**']
    excludes: ['**/build/**', '**/generated/**']
  # Enable these rules individually after reviewing their guides.
  WeakCollectionAssertion:
    active: false
    includes: ['**/src/test/**']
  InterpolatedLogMessage:
    active: false
  ManualSemaphoreHandling:
    active: false
  DecimalToDoubleToString:
    active: false
  WholeValueAssertion:
    active: false
    includes: ['**/src/test/**']
    minFieldAssertions: 2
  LookupInLoop:
    active: false
  RepositoryCallInLoop:
    active: false
    typePatterns: ['.*Repository', '.*Dao', '.*Client', '.*Gateway']
  ParallelMapForInMemoryWork:
    active: false
    functionNames: ['parallelMap', 'pmap']
  NullableCollectionType:
    active: false
    allowedAnnotations: []
  TrivialForwardingHelper:
    active: false
  RedundantReturnVariable:
    active: false
  CommentedOutCode:
    active: false
    minLines: 1
  HardcodedOperationalValue:
    active: false
    includes: ['**/src/main/**']
    allowedHosts: []
  RepeatedParameterGroup:
    active: false
    minParameters: 3
    minOccurrences: 2
  PrivateFileLocalExtension:
    active: false
  BoundedRequestValues:
    active: false
    maxSpanAnnotationNames: 'MaxDateSpan'
  ConstantTimeSecretComparison:
    active: false
    secretNameParts: 'hash,mac,signature,token,secret,apikey'
  SecretsInLogs:
    active: false
    sensitiveNameParts: 'token,password,secret,apikey,connectionstring,cookie,authorization'
    safeProjectionMethods: ''
  SpoofableRequestHeaders:
    active: false
    headerNames: 'x-forwarded-for,x-forwarded-host,x-real-ip,host'
    decisionFunctionNames: 'isInternal,isTrusted,shouldSkip'
    trustedHeaderHelpers: ''
```

Run `./gradlew detektMain detektTest` for [type-resolved analysis](https://detekt.dev/docs/1.23.8/gettingstarted/type-resolution/). The plain `detekt` task does not resolve types. Add matching include patterns if you also run the rule on custom test source sets.

### Installation (Optional for IntelliJ)

In your project root, create a folder called `.idea`.

Create a file called `externalDependencies.xml` and add/merge the following:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="ExternalDependencies">
    <plugin id="detekt" />
  </component>
</project>
```

This will prompt people to install the Detekt IntelliJ plugin when they open your project for the first time.

Then create a second file called `detekt.xml`, and add/merge this content:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project version="4">
  <component name="DetektPluginSettings">
    <option name="enableDetekt" value="true" />
    <option name="enableForProjectResult" value="Accepted" />
    <option name="enableFormatting" value="true" />
    <option name="redirectChannels" value="true" />
    <option name="treatAsErrors" value="true" />
  </component>
</project>
```

This will set the correct settings in the IDE to run Detekt in the background and prompt you if 
there are problems from the IDE itself, instead of waiting for a CLI or CI run.

Note: Detekt rules that work with Type Resolution do not work in the IDE, only in CLI, RE: [this issue](https://github.com/detekt/detekt-intellij-plugin/issues/499)

## Development Setup

1. Clone the repository:

```bash
git clone https://github.com/agoda-com/agoda-kraft.git
```

2. Open the project in IntelliJ IDEA.

What's that? You prefer VS Code? Well, we suppose you could use it, but let's just say JetB... Just kidding, use whatever you like – we're not the IDE police.

3. Build the project:

```bash
./gradlew build
```

4. Run tests:

```bash
./gradlew test
```

To verify a local artifact without an external release, run
`./gradlew -Pversion=0.1.44-SNAPSHOT publish`. Add `build/staging-deploy` from this
checkout as a Maven repository in the consumer, and use
`io.agodadev:agoda-kraft:0.1.44-SNAPSHOT` as its `detektPlugins` coordinate.

## Contributing

We welcome contributions! If you've found a bug or have a feature request, please open an issue. If you'd like to contribute code, please fork the repository and submit a pull request.

Remember, static code analysis isn't about enforcing; it's about educating people. There's a reason we write code in a particular way to keep it consistent and have fewer bugs. We all should be brought in and understand why we are writing code in a particular way. Let code analysis tools be teachers, not police officers, and it'll make for a better engineering culture.

## License

This project is licensed under the Apache 2.0 license - see the [LICENSE](LICENSE) file for details.

## Acknowledgments

- The Kotlin community, for creating a language that's a joy to write (and lint)
- Coffee, for powering our late-night coding sessions
- You, for reading this far. You're the real MVP!

Remember, in the world of code quality, you're either Krafty or you're not. Choose wisely!
