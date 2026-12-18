# Agoda Kraft rules

Agoda Kraft adds [Detekt](https://detekt.dev/) rules for Kotlin. Each finding starts with the rule's ID and links to its guide here. A guide explains what the rule flags, why it matters, how to fix it, and what the rule deliberately leaves alone.

Installation and configuration are in the [README](https://github.com/agoda-com/agoda-kraft#installation).

| ID | Rule | What it flags |
|---|---|---|
| [AG001](AG001.md) | `IgnoredReturnValueRule` | Legacy opt-in check for discarded function results. For new consumers, start with Detekt's built-in `IgnoredReturnValue`; enabling both can report the same call. |
| [AG002](AG002.md) | `ManualExceptionAssertion` | Opt-in check for a manual `try`/`catch` exception assertion in tests. |
| [AG003](AG003.md) | `RedundantTypeQualification` | Opt-in check for package qualifiers on already-imported types in top-level signatures. |
| [AG004](AG004.md) | `LogCaughtExceptionWithCause` | Opt-in check for SLF4J warnings and errors that log a caught exception's message without passing a throwable. |
| [AG005](AG005.md) | `NoTupleReturnInPublicApi` | Opt-in check for `Pair` and `Triple` return types in selected public APIs. |
| [AG006](AG006.md) | `WeakCollectionAssertion` | Opt-in check for test assertions that only check a collection is empty or non-empty, or contains a fragment of its joined text. |
| [AG007](AG007.md) | `InterpolatedLogMessage` | Opt-in check for SLF4J messages built with string templates or concatenation instead of `{}` placeholders. |
| [AG008](AG008.md) | `ManualSemaphoreHandling` | Opt-in check for `Semaphore.acquire()` with a manual `try`/`finally` `release()` instead of `withPermit`. |
| [AG009](AG009.md) | `DecimalToDoubleToString` | Opt-in check for `BigDecimal.toDouble().toString()` (and `toFloat()`). |
| [AG010](AG010.md) | `WholeValueAssertion` | Opt-in check for tests that assert several fields of one value instead of the whole value. |
| [AG011](AG011.md) | `LookupInLoop` | Heuristic opt-in check for linear lookups on an outer collection inside a loop. |
| [AG012](AG012.md) | `RepositoryCallInLoop` | Heuristic opt-in check for repository/client calls made once per loop iteration. |
| [AG013](AG013.md) | `ParallelMapForInMemoryWork` | Opt-in check for configured parallel-map helpers whose lambda does only in-memory work. |
| [AG014](AG014.md) | `NullableCollectionType` | Heuristic opt-in check for nullable standard collection types in signatures and properties. |
| [AG015](AG015.md) | `TrivialForwardingHelper` | Heuristic opt-in check for private helpers that only forward their parameters to one call. |
| [AG016](AG016.md) | `RedundantReturnVariable` | Opt-in check for a local `val` that is returned immediately. |
| [AG017](AG017.md) | `CommentedOutCode` | Heuristic opt-in check for commented-out Kotlin code. |
| [AG018](AG018.md) | `HardcodedOperationalValue` | Heuristic opt-in check for hardcoded URLs and named timeout/retry-style integer arguments. |
| [AG019](AG019.md) | `RepeatedParameterGroup` | Heuristic opt-in check for the same group of parameters repeated across functions in a file. |
| [AG020](AG020.md) | `PrivateFileLocalExtension` | Heuristic opt-in check for a private top-level extension used once in its file. |
| [AG021](AG021.md) | `SecretsInLogs` | Opt-in check for a secret or a whole request written to a log or logging context. |
| [AG022](AG022.md) | `ConstantTimeSecretComparison` | Opt-in check for a non-constant-time comparison of a secret, MAC, or signature. |
| [AG023](AG023.md) | `SpoofableRequestHeaders` | Opt-in check for a trust or skip decision that reads a client-supplied header such as X-Forwarded-For. |
| [AG024](AG024.md) | `BoundedRequestValues` | Heuristic opt-in check for an unbounded collection or date range on a type received as a request body. |