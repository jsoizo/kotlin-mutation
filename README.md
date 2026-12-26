# Kotlin Mutation

A Gradle plugin for mutation testing Kotlin Multiplatform projects. The `testMutant` task changes one expression at a time and reports whether `jvm` and `macosArm64` tests detect each mutation.

## Mutations

| Code | Mutations |
| --- | --- |
| `<`, `<=`, `>`, `>=` | Switch whether the comparison includes its boundary (`<` ↔ `<=`, `>` ↔ `>=`) |
| `if (c)` | Replace the condition with `false`, and also with `true` if an `else` or `else if` follows |
| Branch of a `when` | Replace the branch condition with `false`. `1, 2 ->` counts as one condition |
| `a && b`, `a \|\| b` | Keep only `a`, and keep only `b` |
| `==`, `!=`, `===`, `!==`, `is`, `!is`, `in`, `!in`, `!x` | Negate, unless the expression is the condition of an `if` or `when`, or an operand of `&&` or `\|\|` |
| `a ?: b` | Always use `b`; `a` is still evaluated |
| `a?.b`, `a?.b()`, `a?.b = c` | Always return `null` without accessing `b`; `a` is still evaluated |
| `a as? T` | Always return `null`; `a` is still evaluated |
| Calls whose value is unused, such as `list.add(1)`, `list += 1`, `map[k] = v`, or `require(x > 0)` | Skip the call and its arguments; the report shows `Unit` as the replacement |
| `true`, `false` | Flip the literal |
| `+`, `-`, `*`, `/`, `%`, unary `-` | `+` ↔ `-`, `*` ↔ `/`, `%` → `*`, if the type has a matching operator; `-x` → `x` |
| `++`, `--` | `++` ↔ `--`, both prefix and postfix, if the type has a matching operator |
| `+=`, `-=`, `*=`, `/=`, `%=` | `+=` ↔ `-=`, `*=` ↔ `/=`, `%=` → `*=`, if the type has a matching operator |
| `..`, `..<`, `until` | Switch whether the range includes its end (`..` ↔ `..<`, `until` → `..`) |
| `break`, `continue` | Swap the two jumps (`break` ↔ `continue`), keeping the label |
| `u.copy(name = n)` on a data class | Omit one argument, so the property keeps its old value; the argument is still evaluated |

For the exact rules of each mutation and how its status is decided, see the [mutation specification](docs/mutations.md).

## Try the sample

Run the sample with JDK 25; CI also tests JVM-only runs on JDK 17. The `macosArm64` target requires an Apple Silicon Mac with Xcode Command Line Tools.

```sh
./gradlew testMutant
```

- To run only the JVM target, pass `-Pmutation.targets=jvm`.
- To test a specific Kotlin patch version, pass `-Psample.kotlinVersion=2.4.10`.

When the task finishes, open `sample/build/mutation/report.html`.

On macOS Arm64, change `fitsCarryOn(11)` to `fitsCarryOn(10)` in [`sample/src/macosArm64Test/kotlin/CarryOnTest.kt`](sample/src/macosArm64Test/kotlin/CarryOnTest.kt) and run `./gradlew testMutant` again. The `macosArm64` result for `fitsCarryOn` changes from `SURVIVED` to `KILLED`.

## Use the plugin in your project

The plugin is not published to a remote repository; build and install it to `mavenLocal()` from source. It resolves the compiler plugin matching your Kotlin Gradle plugin when you run mutation tests, and rejects prerelease and unsupported Kotlin versions. Other build tools can [use the compiler plugin directly](docs/compiler-plugin.md).

| Kotlin line | Tested Kotlin / Gradle versions |
| --- | --- |
| 2.3 | 2.3.10 (Gradle 9.9.4), 2.3.21 (Gradle 9.3.0) |
| 2.4 | 2.4.10 (Gradle 9.9.4), 2.4.21 (Gradle 9.9.4) |
| 2.5 | 2.5.0 (Gradle 9.9.4) |

CI runs every pair on the JVM. Releases and manual `workflow_dispatch` runs also test 2.3.21, 2.4.21, and 2.5.0 on macOS Arm64. Other patch releases in these lines use the same compiler plugin but are not tested.

1. In this repository, run `./gradlew :publishToMavenLocal :compiler:publishToMavenLocal`.
2. Add `mavenLocal()` to the plugin repositories in your project's `settings.gradle.kts`:

   ```kotlin
   pluginManagement {
       repositories {
           mavenLocal()
           gradlePluginPortal()
           mavenCentral()
       }
   }
   ```

3. Apply the plugin in your KMP module's `build.gradle.kts`:

   ```kotlin
   plugins {
       kotlin("multiplatform") version "2.5.0"
       id("com.jsoizo.kotlin-mutation") version "0.1.0-SNAPSHOT"
   }
   ```

4. Add `mavenLocal()` to the project's dependency repositories so the mutation task can resolve the local compiler plugin. Once the compiler plugin is released, `mavenCentral()` serves this role.
5. Run `./gradlew testMutant` for a single-module project, or `./gradlew :shared:testMutant` for a `shared` subproject. Open `build/mutation/report.html` in that module, or read `build/mutation/report.json` for machine-readable output.

### Exclude slow tests

The tests run once per covered mutation, so a few slow tests can take most of the time. To leave them out of mutation testing, list them in `build.gradle.kts`:

```kotlin
mutation {
    excludedTests.add("com.example.LargeFileTest")
    excludedTests.add("*.CsvTest.readsManyRows*")
}
```

The patterns work as in Gradle's [test filter](https://docs.gradle.org/current/userguide/java_testing.html#test_filtering) and apply to all targets. Start each one with the package or `*.`, because Kotlin/Native does not match a class name alone. Tasks such as `jvmTest` still run these tests. A mutation that only an excluded test detects becomes `SURVIVED` or `NO_COVERAGE`. The report lists the patterns.

### Exclude operators and calls

The plugin uses every [mutation operator](docs/mutations.md#operators-at-a-glance). To create fewer mutations, list the operators to leave out and the functions whose calls must not be skipped:

```kotlin
import com.jsoizo.mutation.MutationOperator

mutation {
    excludedOperators.add(MutationOperator.BOOLEAN_LITERAL)
    excludedCalls.add("com.example.Logger.debug")
    excludedCalls.add("com.example.metrics.*")
}
```

- `excludedCalls` takes qualified function names. `*` matches any text, including dots. The name of a class or interface function also matches the functions that override it. For an extension function, use the package name, such as `kotlin.collections.sort`. For a function of a companion object, include the object, such as `com.example.Service.Companion.audit`. A type alias does not match. For example, use `java.lang.StringBuilder` instead of `kotlin.text.StringBuilder` on the JVM.
- `excludedCalls` affects only the mutation that skips the whole call. The arguments still get mutations.

The report lists both settings. There is no warning for a name in `excludedCalls` that matches no function.

### Stop at the first failed test

One failed test is enough to detect a mutation. To skip the rest of the tests after that, turn on `failFast` in `build.gradle.kts`:

```kotlin
mutation {
    failFast = true
}
```

To override this setting for one run, pass `-Pmutation.failFast=true` or `-Pmutation.failFast=false`.

The setting is off by default because the report then does not list every test that detects a mutation. The baseline still runs all tests. A mutation can change from `TIMEOUT` to `KILLED` if a test fails before another test hangs.

## Read the results

Each row in `report.html` represents one mutation, showing its location, source line, mutation operator, change (`original → replacement`), and status per target. Distinct mutations at the same position appear on separate rows.

| Status | Meaning |
| --- | --- |
| `KILLED` | At least one test failed, or the test process crashed after reaching the mutation. Lists failing tests, or a reason if no failing test was recorded. With [`failFast`](#stop-at-the-first-failed-test), the list is incomplete. |
| `SURVIVED` | All tests passed with the mutation active. Notes when the test set differs from the baseline. |
| `NO_COVERAGE` | The baseline run never reached a state where the mutation could change the result. For example, replacing a condition with `false` has no coverage if the condition was never true, and `a ?: b` and `a?.b` have none if `a` was always `null`. |
| `ABSENT` | This target's manifest does not contain this mutation. |
| `ERROR` | The baseline did not pass, Gradle failed (for example, in a `doLast` action after the tests passed), the mutation sites changed during the run, or the manifest, hit markers, or test XML were missing, invalid, or inconsistent. See logs in `build/mutation/<target>/`. |
| `TIMEOUT` | The run reached the mutation and exceeded the time limit (for example, an infinite loop). Counts as detected. If the baseline exceeds its time limit, its status is `TIMEOUT` and the task fails. |

If the baseline does not pass or any mutation ends in `ERROR`, the task fails. `SURVIVED` and `TIMEOUT` mutations do not fail the build.

### Time limits

For each target, the plugin compiles and links the tests, runs them once without mutations as the baseline, and then runs them once per covered mutation. It turns off Kover in the baseline and in the runs for mutations.

| Gradle run | Default time limit |
| --- | --- |
| Compile and link (including Kotlin/Native toolchain download) | None |
| Baseline | 180 seconds |
| Each mutation, after the tests reached it | 3 × baseline duration + 10 seconds |
| Each mutation, until the tests reach it | 180 seconds, or the limit above if that is longer |

To set a fixed limit for the baseline and every mutation, pass `-Pmutation.timeoutSeconds=<seconds>` (for example, `-Pmutation.timeoutSeconds=300`). A run for a mutation gets this limit twice: until it reaches the mutation, and again after that. If slow tests end in `TIMEOUT`, or in `ERROR` with the reason `Gradle exceeded …`, increase this limit.

### JSON report

`report.json` contains a top-level `schemaVersion` (`1`), a `targets` object, and the values of `excludedTests`, `excludedOperators`, and `excludedCalls` if there are any. Each target has a `baseline` result and a `mutants` array. If the list of mutations could not be loaded, `manifestError` replaces `baseline`. `skippedSources` lists sources outside the module directory. Each mutant has these fields:

| Field | Meaning |
| --- | --- |
| `id` | Numeric identifier unique within the target. The same mutation can have a different `id` on another target. |
| `file` | Source file path, relative to the module directory. |
| `line`, `column` | 1-based start position of the mutated expression. |
| `endLine`, `endColumn` | 1-based end position of the mutated expression (`endColumn` is exclusive). |
| `mutatorName` | Operator category (such as `EqualityOperator`), following [Stryker mutator names](https://stryker-mutator.io/docs/mutation-testing-elements/supported-mutators/) where applicable. Unlike in Stryker, `LogicalOperator` keeps one operand instead of swapping `&&` and `\|\|`. |
| `original`, `replacement` | Source text of the expression before and after mutation (for example, `a < b` and `a <= b`). |
| `status` | One of `KILLED`, `SURVIVED`, `NO_COVERAGE`, `ERROR`, or `TIMEOUT`. (`ABSENT` appears only in `report.html`.) |
| `reason`, `log`, `failedTests` | Optional run details. Each field is omitted when not applicable. `log` is relative to `report.json`. |

## Limitations

- Supports only JVM and macOS Arm64 targets.
- Skips expressions in `const val` initializers, annotation arguments and their defaults, and default arguments of `expect` declarations.
- Skips changes to a check that a smart cast depends on, because they would only cause a `NullPointerException` or `ClassCastException`. For example, `x != null && x.length > 0` is not reduced to `x.length > 0`.
- Skips the branches of an exhaustive `when` without `else`, because no other branch could match.
- Still evaluates a condition that is replaced with `true` or `false`, and the left operand when only the right operand of `&&` or `||` is kept, including their side effects.
- Skips a `?.` or `as?` directly followed by `?:` or another `?.`, because the change to the later operator gives the same result: `a?.b ?: c` has one mutation, `c`.
- Does not remove calls that never return (such as `error("x")`), calls that initialize a variable (such as `run { y = 1 }` for `val y: Int`), or calls whose value is returned, including `fun close() = connection.close()`. Assignments to variables, properties, and array elements, such as `array[i] = x`, are not removed either.
- Can remove a call that a smart cast depends on, such as `require(x != null)`. On Native, a later use of `x` can then crash the whole test process.
- Does not flip `true` in `while (true)`, flip the branches of an exhaustive `when` without `else`, or remove the sign of a literal such as `-1`.
- Mutates arithmetic only if a matching operator has the same parameters and the same result type. For example, `string + x`, `map + pair`, and `duration / duration` have none. Removes a unary `-` only if the operand has the type of the result, except for `Byte` and `Short`.
- Mutates only `Int`, `Long`, `Short`, `Byte`, `Char`, and unsigned ranges written with an operator. Skips `Double` and other `Comparable` ranges, where `..` and `..<` have different types, user-defined range operators, and calls such as `a.rangeTo(b)` and `a.until(b)`.
- Skips a `break` or `continue` when later code needs what the swapped jump leaves out: the initialization of a variable, a check that a smart cast depends on, or a `return` from a function that needs a result.
- Skips Kotlin sources that resolve outside the module directory, including symlinks to external files. `testMutant` warns about each skipped source.
- Runs standard Gradle test tasks as separate subprocesses on Unix hosts only.
- Supports one `testMutant` run at a time per checkout. Do not edit the module during a run. Changes that leave the mutation sites unchanged, such as edits to a test, may go undetected.

## License

[MIT](LICENSE)

## Publishing a release

Set the release number in `gradle/libs.versions.toml` and publish a GitHub release with that exact tag, for example `0.1.0`. The [release workflow](.github/workflows/release.yml) runs CI, including the macOS Arm64 jobs, verifies both local publications, publishes the signed compiler artifacts to Maven Central, then publishes the Gradle plugin after the compiler artifacts resolve from Maven Central.

Configure the following GitHub Actions environment secrets:

| Environment | Secrets |
| --- | --- |
| `maven-central` | `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD` (for a passphrase-protected key) |
| `gradle-plugin-portal` | `GRADLE_PUBLISH_KEY`, `GRADLE_PUBLISH_SECRET` |

Run `./gradlew publishLocalPlugins` to publish the Gradle plugin and marker to `build/repo` and the compiler JARs to `build/compiler-repo`. Run `./gradlew checkSample checkGradleIntegration -Pmutation.targets=jvm` to verify consumption from those repositories.

If the Plugin Portal job fails after Maven Central succeeds, rerun the failed job from the same workflow run.
