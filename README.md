# Agoda Kraft

Welcome to Agoda Kraft, where we kraftily craft Kotlin code quality tools! 🛠️

## What is Agoda Kraft?

Agoda Kraft provides custom [Detekt](https://detekt.dev/) rules for Kotlin. Keep ktlint separate for formatting; Kraft does not register a ktlint ruleset.

## Rules

- [`IgnoredReturnValueRule` (AG001)](doc/AG001.md): legacy opt-in check for discarded function results. For new consumers, start with Detekt's built-in `IgnoredReturnValue`; enabling both can report the same call.
- [`ManualExceptionAssertion` (AG002)](doc/AG002.md): opt-in check for a manual `try`/`catch` exception assertion in tests.
- [`RedundantTypeQualification` (AG003)](doc/AG003.md): opt-in check for package qualifiers on already-imported types in top-level signatures.
- [`LogCaughtExceptionWithCause` (AG004)](doc/AG004.md): opt-in check for SLF4J warnings and errors that log a caught exception's message without passing a throwable.
- [`NoTupleReturnInPublicApi` (AG005)](doc/AG005.md): opt-in check for `Pair` and `Triple` return types in selected public APIs.

## Getting Started

### Prerequisites

- **Build Kraft:** JDK 17 and the Gradle 8.12.1 wrapper. Kraft compiles with Kotlin 2.0.21 to match the Detekt 1.23.8 compiler and API.
- **Run Kraft:** Detekt **1.23.8**. The Kotlin version used to compile the analyzed service is separate from Detekt's internal compiler. The generated service compatibility check used Kotlin **2.3.20**, Gradle **9.6.1**, and JDK **21**. This does not imply Detekt 1.x supports every Kotlin 2.3 language feature.

### Installation

Apply the [Detekt 1.23.8 Gradle plugin](https://detekt.dev/docs/1.23.8/gettingstarted/gradle/) to the JVM project and add Kraft to its `detektPlugins` configuration. If your build conventions already supply Detekt, apply it without redeclaring a plugin version.

```kotlin
dependencies {
    detektPlugins("io.agodadev:agoda-kraft:<published-version>")
}
```

Enable the rules you want in the YAML file your Detekt extension loads:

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
