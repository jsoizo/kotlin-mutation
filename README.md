# Kotlin Mutation

Find missing boundary tests in Kotlin Multiplatform projects. Run `testMutant` to see which changes from `<` to `<=` your JVM and macOS tests catch.

## Try the sample

The sample was tested on JDK 25. JVM-only projects were also tested on JDK 17. Running the macOS target also requires an Apple Silicon Mac with Xcode command-line tools.

```sh
./gradlew testMutant
```

For JVM only, run `./gradlew testMutant -Pmutation.targets=jvm`. Open `sample/build/mutation/report.html` after the run.

In [the macOS test](sample/src/macosArm64Test/kotlin/CarryOnTest.kt), change the bag weight from 11 to 10 and run again. The macOS result for `fitsCarryOn` should change from **SURVIVED** to **KILLED**.

## Use the plugin in your project

This preview is available from source. Use Kotlin Multiplatform 2.5.0 and Gradle 9.9.4. The supported target names are `jvm` and `macosArm64`.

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

4. Run `./gradlew testMutant` in a single-module project or `./gradlew :shared:testMutant` for a module named `shared`. Open `build/mutation/report.html` in that module. For automation, use `build/mutation/report.json`.

## Read the results

| Result | Meaning |
| --- | --- |
| KILLED | The report lists the tests that failed when the comparison changed. |
| SURVIVED | All tests passed. Try testing the exact boundary. |
| NO_COVERAGE | No test recorded a visit to this comparison. |
| ABSENT | This target has no matching mutation. |
| ERROR or TIMEOUT | The run was inconclusive. Check the logs in `build/mutation/`. |

The task fails on a broken baseline, error or timeout. Surviving mutations do not fail the build. Increase the per-run timeout with `-Pmutation.timeoutSeconds=300` if a cold build needs more than 180 seconds.

The preview covers simple comparisons of non-null `Int` parameters with other parameters or integer literals. The preview uses the standard Gradle test tasks on Unix hosts. Run one mutation session at a time per checkout.

[MIT License](LICENSE)
