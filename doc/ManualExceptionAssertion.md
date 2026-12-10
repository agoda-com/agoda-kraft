# ManualExceptionAssertion

Prefer the test framework’s exception assertion over a manual `try`/`catch` with a `fail()` sentinel. The exception expectation is explicit, and the returned exception can be inspected separately.

```kotlin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail

try {
    service.load("missing")
    fail<Unit>("expected exception")
} catch (e: IllegalArgumentException) {
    assertEquals("missing", e.message)
}
```

```kotlin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertThrows

val error = assertThrows<IllegalArgumentException> { service.load("missing") }
assertEquals("missing", error.message)
```

For `kotlin.test`, use `assertFailsWith`.

The rule requires type resolution. It checks a single call followed by the framework’s resolved `fail()`, a single catch for an `Exception` subtype more specific than `Exception` itself, and a catch body containing only assertions from the same framework. It skips `finally`, multiple catches, and `try` expressions whose result is used. It does not attempt to judge assertion quality or offer an automatic rewrite.

Enable it only for test sources; see the [example configuration](../README.md#installation).
