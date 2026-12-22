# Kotlin Mutation

A Gradle plugin for mutation testing Kotlin Multiplatform projects. The `testMutant` task mutates `Int` `<` comparisons to `<=` and reports which mutations your `jvm` and `macosArm64` tests catch.

## Try the sample

Run the sample with JDK 25 (JVM-only runs are also tested on JDK 17). Running the `macosArm64` target requires an Apple Silicon Mac with Xcode Command Line Tools.

```sh
./gradlew testMutant
```

To run only the JVM target, pass `-Pmutation.targets=jvm`. When the task finishes, open `sample/build/mutation/report.html`.

In [the macOS test](sample/src/macosArm64Test/kotlin/CarryOnTest.kt), change `fitsCarryOn(11)` to `fitsCarryOn(10)` and run `testMutant` again. The `macosArm64` result for `fitsCarryOn` changes from **SURVIVED** to **KILLED**.

## Use the plugin in your project

This preview is not published to a remote repository yet, so build and install it to `mavenLocal()` from source. A single plugin version supports all listed Kotlin release lines: it selects a bundled compiler plugin matching the Kotlin Gradle plugin's major and minor version, and fails before running tests on prerelease or unsupported versions.

| Kotlin line | Tested Kotlin / Gradle versions |
| --- | --- |
| 2.3 | 2.3.10 (Gradle 9.9.4), 2.3.21 (Gradle 9.3.0) |
| 2.4 | 2.4.10 (Gradle 9.9.4), 2.4.21 (Gradle 9.9.4) |
| 2.5 | 2.5.0 (Gradle 9.9.4) |

CI runs every pair on the JVM. A manually started run also covers 2.3.21, 2.4.21, and 2.5.0 on macOS Arm64.

Other patch releases in these lines use the same compiler plugin as the tested versions, but are untested. To run the sample in this repository against a specific Kotlin patch version, pass `-Psample.kotlinVersion=2.4.10` to `./gradlew testMutant`.

1. In this repository, run `./gradlew publishToMavenLocal`.
2. Add `mavenLocal()` to the plugin repositories in your project's `settings.gradle.kts`.

   ```kotlin
   pluginManagement {
       repositories {
           mavenLocal()
           gradlePluginPortal()
           mavenCentral()
       }
   }
   ```

3. Apply the plugin in your KMP module's `build.gradle.kts`.

   ```kotlin
   plugins {
       kotlin("multiplatform") version "2.5.0"
       id("com.jsoizo.kotlin-mutation") version "0.1.0-SNAPSHOT"
   }
   ```

4. Run `./gradlew testMutant` for a single-module project, or `./gradlew :shared:testMutant` for a module named `shared`. Open `build/mutation/report.html` in that module. Machine-readable output is written to `build/mutation/report.json`.

## Read the results

Each row in `report.html` is one mutation. It shows the source location and line, the mutation operator, the change as `original → replacement`, and the status for each target. Different mutations at the same location get separate rows.

| Status | Meaning |
| --- | --- |
| KILLED | At least one test failed under the mutation, or the test process crashed after reaching it. The report lists the failing tests, or gives a reason if no failing test was recorded. |
| SURVIVED | All tests passed despite the mutation. If the set of tests differs from the baseline, the report says so. |
| NO_COVERAGE | The baseline run never executed this comparison. |
| ABSENT | This target's manifest does not contain this mutation. |
| ERROR | The baseline did not pass, Gradle itself failed, the mutations changed after the baseline because a source file was edited, or the run produced invalid or inconsistent evidence. See logs under `build/mutation/<target>/`. |
| TIMEOUT | The run reached the mutation and then exceeded the time limit, for example because of an infinite loop. This counts as detected. If the baseline itself exceeds its limit, the task fails. |

The task fails if the baseline does not pass or if any mutation ends in `ERROR`. Mutations that end in `SURVIVED` or `TIMEOUT` do not fail the build.

### Time limits

For each target, the plugin compiles and links the tests, runs them once without a mutation as the baseline, and then runs them once per covered mutation.

| Gradle run | Default time limit |
| --- | --- |
| Compile and link, including the Kotlin/Native toolchain download | None |
| Baseline | 180 seconds |
| Each mutation | 3 × the baseline duration + 10 seconds |

To use a fixed limit for the baseline and every mutation instead, pass `-Pmutation.timeoutSeconds=300`. Raise it if mutations that are only slow end in `TIMEOUT`.

### JSON report

`report.json` has a top-level `schemaVersion`, currently `1`, and a `targets` object. Each target has its `baseline` result and a `mutants` array. Each mutant has these fields:

| Field | Meaning |
| --- | --- |
| `id` | Number of the mutant within this target. The same mutation can have a different `id` on another target. |
| `file` | Source file path, relative to the module directory. |
| `line`, `column` | Start of the mutated expression, counted from 1. |
| `endLine`, `endColumn` | End of the mutated expression, counted from 1. `endColumn` is exclusive: it is the column just after the last character. |
| `mutatorName` | Mutation operator category, such as `EqualityOperator`. Names follow [Stryker](https://stryker-mutator.io/docs/mutation-testing-elements/supported-mutators/) where it has a matching category. |
| `original`, `replacement` | Full source text of the expression before and after the mutation, such as `a < b` and `a <= b`. |
| `status` | One of the statuses above, except `ABSENT`, which appears only in `report.html`. |
| `reason`, `log`, `failedTests` | Details of the run. Each field is omitted when it does not apply. |

## Current limitations

- Supports only the `jvm` and `macosArm64` targets.
- Mutates only `<` to `<=` on non-null `Int` comparisons whose operands are regular parameters, local `val`/`var` declarations, or integer literals (with at least one parameter or local variable).
- Skips such comparisons in default arguments of `expect` declarations.
- Runs the standard Gradle test tasks as separate subprocesses on Unix hosts only.
- Supports one `testMutant` session at a time per checkout. Do not edit the module while it runs: an edit that leaves the list of mutations unchanged, such as one in a test, is not detected.

[MIT License](LICENSE)
