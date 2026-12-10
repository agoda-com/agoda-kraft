# RedundantTypeQualification

Prefer an already imported type's short name in top-level function and property signatures. This is the subset of the [Supply import standard](https://shiplean.agodadev.io/p/KB/items/KB-2/attachments/39f0a75b-fb44-49be-9b24-ce44191d13fe) Kraft can check conservatively on stable Detekt 1.23.8.

```kotlin
import java.time.Instant

fun timestamp(): java.time.Instant = Instant.EPOCH
```

Prefer:

```kotlin
import java.time.Instant

fun timestamp(): Instant = Instant.EPOCH
```

The rule requires type resolution and an existing, unaliased explicit import of the same classifier. It skips nested declarations, signatures with type parameters, and conflicting imports. It does not suggest adding imports or shorten constructor calls or other expressions. This avoids recommending changes that might alter name resolution.

Enable the rule in the [example configuration](../README.md#installation).
