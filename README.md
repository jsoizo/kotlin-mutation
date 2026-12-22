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
       id("io.github.jsoizo.kotlin-mutation") version "0.1.0-SNAPSHOT"
   }
   ```

4. Run `./gradlew testMutant` for a single-module project, or `./gradlew :shared:testMutant` for a module named `shared`. Open `build/mutation/report.html` in that module. Machine-readable output is written to `build/mutation/report.json`.

## Read the results

| Status | Meaning |
| --- | --- |
| KILLED | At least one test failed under the mutation. The report lists the failing tests. |
| SURVIVED | All tests passed despite the mutation. |
| NO_COVERAGE | The baseline run never executed this comparison. |
| ABSENT | This target's manifest has no mutation at this source location. |
| ERROR | The baseline failed or the run produced invalid or inconsistent evidence. See logs under `build/mutation/<target>/`. |
| TIMEOUT | A baseline or mutant Gradle run exceeded the timeout. See logs under `build/mutation/<target>/`. |

The task fails if the baseline does not pass or if any mutation ends in `ERROR` or `TIMEOUT`. Surviving mutations do not fail the build. The default timeout per Gradle run is 180 seconds; override it with `-Pmutation.timeoutSeconds=300` for slower cold builds.

## Current limitations

- Supports only the `jvm` and `macosArm64` targets.
- Mutates only `<` to `<=` on non-null `Int` comparisons whose operands are regular parameters, local `val`/`var` declarations, or integer literals (with at least one parameter or local variable).
- Runs the standard Gradle test tasks as separate subprocesses on Unix hosts only.
- Supports one `testMutant` session at a time per checkout.

[MIT License](LICENSE)
