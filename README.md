# Komutant

A Gradle plugin for mutation testing Kotlin Multiplatform and Kotlin/JVM projects. Runs `testMutant` against JVM tests, Android host tests, Kotlin/JS and Kotlin/Wasm on Node.js, Linux x86-64 tests, Windows x64 tests, macOS Arm64 tests, and iOS, tvOS, and watchOS simulator tests.

For Kotlin/Wasm WASI targets, `testMutant` runs the tests with [Wasmtime](#wasmtime).

See [mutation operators](docs/mutations.md#mutation-operators-at-a-glance) for what gets mutated, and [compiler plugin docs](docs/compiler-plugin.md) if you are not using Gradle.

## Requirements

| Kotlin | Gradle |
| --- | --- |
| 2.3.10, 2.4.10, 2.4.21, 2.5.0 | 9.9.4 |
| 2.3.21 | 9.3.0 |

- Stable Kotlin 2.3, 2.4, and 2.5 releases on Unix hosts. On Windows x64, only `jvm` and `mingwX64` targets with Kotlin 2.5.0, Gradle 9.9.4, and JDK 25.
- JDK 25 (JDK 17 works for JVM-only runs).
- Android host tests: Android SDK (`com.android.kotlin.multiplatform.library`; AGP 9.5 requires Gradle 9.6+, AGP 8.13 requires Gradle < 9.6). No emulator or device required.
- `linuxX64` requires a Linux x86-64 host.
- `mingwX64` requires a Windows x64 host.
- `macosArm64`: Apple Silicon and Xcode Command Line Tools.
- `iosSimulatorArm64`, `tvosSimulatorArm64`, and `watchosSimulatorArm64`: Apple Silicon, Xcode, and a simulator runtime and device for each target you run.

If another compiler plugin transforms code before Komutant and affects the mutation report, consider [running Komutant before that plugin](docs/compiler-plugin.md#compiler-plugin-ordering) with `-Xcompiler-plugin-order`.

## Quick start

Komutant resolves its Kotlin compiler plugin through your project's dependency repositories. If your build already uses Maven Central or a mirror that serves the compiler plugin, you're set. Otherwise, add `mavenCentral()` to your dependency repositories.

Apply Komutant from the Gradle Plugin Portal in your module's `build.gradle.kts`:

```kotlin
plugins {
    kotlin("multiplatform") version "2.5.0" // or kotlin("jvm")
    id("com.jsoizo.komutant") version "0.1.0"
}
```

Preview the run with `planMutant`, then run `testMutant`:

```sh
./gradlew planMutant
./gradlew testMutant
```

`planMutant` compiles the mutants and runs the baseline without testing any mutants, prints per-file mutant counts and the slowest baseline tests where timing data is available, and leaves the previous report unchanged. Use it to pick targets or exclude slow tests before a long `testMutant` run.

The plan is written to `<module>/build/komutant/plan.json`. Reports are written to `<module>/build/komutant/report.html` and `report.json`.

To resolve the Gradle plugin from Maven Central, add `mavenCentral()` to `pluginManagement.repositories` in `settings.gradle.kts`.

### SNAPSHOT builds

To try unreleased changes from `main`, choose a [published snapshot version](https://central.sonatype.com/repository/maven-snapshots/com/jsoizo/komutant/maven-metadata.xml) and replace `<version>-SNAPSHOT` in the example below. Snapshots are unstable and may change between builds.

Add the snapshot repository to `pluginManagement.repositories` for the Gradle plugin and to your module's dependency repositories for the compiler plugin:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        maven("https://central.sonatype.com/repository/maven-snapshots/") {
            mavenContent { snapshotsOnly() }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}
```

```kotlin
// build.gradle.kts
plugins {
    kotlin("multiplatform") version "2.5.0" // or kotlin("jvm")
    id("com.jsoizo.komutant") version "<version>-SNAPSHOT"
}

repositories {
    mavenCentral()
    maven("https://central.sonatype.com/repository/maven-snapshots/") {
        mavenContent { snapshotsOnly() }
    }
}
```

## Platforms

By default, `planMutant` and `testMutant` run every supported target that can execute on the current host. Restrict them with `platforms` in `build.gradle.kts`, or override for a single run with `-Pkomutant.targets=<names>`:

```kotlin
import com.jsoizo.komutant.MutationPlatform

komutant {
    platforms.add(MutationPlatform.JVM)
}
```

`MutationPlatform.JVM` selects all JVM targets, including custom names such as `jvm("desktop")`. For Kotlin/Native test availability by target and host, see the **Running tests** column in [Kotlin/Native supported targets and hosts](https://kotlinlang.org/docs/native-target-support.html#target-tiers).

### Node.js

On Linux or macOS with Kotlin 2.5 or later, configure `nodejs()` in your Kotlin Multiplatform module. The Kotlin Gradle plugin downloads Node.js by default. If you supply your own runtime, use Node.js 22.3 or later for `process.getBuiltinModule`.

```kotlin
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
kotlin {
    wasmJs { nodejs() }
    js { nodejs() }
    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
}
```

| Target | Platform | Default test task | Runner |
| --- | --- | --- | --- |
| `wasmJs` | `MutationPlatform.WASM_JS` | `wasmJsNodeTest` | Kotlin/Wasm on Node.js |
| `js` | `MutationPlatform.JS` | `jsNodeTest` | Mocha on Node.js |

Komutant runs only the Node.js task when the target also has browser tests. For a custom target such as `wasmJs("web")`, pass the declared name with `-Pkomutant.targets=web`.

```sh
./gradlew planMutant -Pkomutant.targets=wasmJs,js
./gradlew testMutant -Pkomutant.targets=wasmJs,js
```

### Wasmtime

On Linux or macOS with Kotlin 2.5 or later, configure `wasmtime()` for your Kotlin/Wasm WASI target. The Kotlin Gradle plugin downloads Wasmtime by default.

```kotlin
@OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
kotlin {
    wasmWasi { wasmtime() }
    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
}
```

Use `MutationPlatform.WASM_WASI` to select these targets by platform. The default test task is `wasmWasiWasmtimeTest`. For a custom target name, pass the name you declared in the `kotlin` block.

```sh
./gradlew planMutant -Pkomutant.targets=wasmWasi
./gradlew testMutant -Pkomutant.targets=wasmWasi
```

### Android host tests

For modules applying `com.android.kotlin.multiplatform.library`, opt in to run `commonTest` and `androidHostTest` on the host JVM and add host-only dependencies inside `configureEach`:

```kotlin
komutant {
    enableAndroidHostTests.set(true)
}

kotlin.sourceSets.configureEach {
    if (name == "androidHostTest") {
        dependencies { implementation(kotlin("test-junit")) }
    }
}
```

```sh
./gradlew planMutant -Pkomutant.targets=android
./gradlew testMutant -Pkomutant.targets=android
```

`check` and `allTests` are unaffected. `com.android.library` with `androidTarget()` and emulator/device tests are not supported.

### Windows x64

Run in PowerShell:

```powershell
.\gradlew.bat planMutant '-Pkomutant.targets=mingwX64'
.\gradlew.bat testMutant '-Pkomutant.targets=mingwX64'
```

For `mingwX64`, the paths of `TEMP`, `TMP`, and the Gradle user home can contain only characters in the Windows system code page. The project path has no such limit. After changing `TEMP` or `TMP`, run `.\gradlew.bat --stop` because on Windows mutation workers use a Gradle daemon even with `org.gradle.daemon=false`, so running daemons keep the old path. Avoid holding `report.html`, `report.json`, or `plan.json` open in a program that locks the file during a run, or the next report write can fail.

### Apple simulators

| Target | Install the runtime |
| --- | --- |
| `iosSimulatorArm64` | `xcodebuild -downloadPlatform iOS` |
| `tvosSimulatorArm64` | `xcodebuild -downloadPlatform tvOS` |
| `watchosSimulatorArm64` | `xcodebuild -downloadPlatform watchOS` |

Run `xcrun simctl list devices available`. If it lists no device for the target's runtime, add one in Xcode under **Window > Devices and Simulators**. The device can be shut down when Gradle starts.

Pass the target name to run one simulator at a time:

```sh
./gradlew planMutant -Pkomutant.targets=tvosSimulatorArm64
./gradlew testMutant -Pkomutant.targets=tvosSimulatorArm64
```

Because `testMutant` runs every declared simulator target on macOS by default, it fails if one lacks a runtime unless you restrict selection with `-Pkomutant.targets` or `platforms`.

## Configuration

Configure the plugin with the `komutant` block (see [`MutationExtension`](src/main/kotlin/com/jsoizo/komutant/MutationExtension.kt)):

```kotlin
import com.jsoizo.komutant.MutationOperator
import com.jsoizo.komutant.MutationPlatform

komutant {
    platforms.add(MutationPlatform.JVM)
    include("**/domain/**")
    exclude("**/generated/**")
    excludedTests.add("*.SlowTest")
    includedOperators.add(MutationOperator.BOUNDARY)
    excludedOperators.add(MutationOperator.BOOLEAN_LITERAL)
    excludedCalls.add("com.example.Logger.debug")
    failFast = true
    baselineTimeoutSeconds = 1800
}
```

- **`include` / `exclude`:** Case-sensitive, Gradle [`include` and `exclude` syntax](https://docs.gradle.org/current/userguide/working_with_files.html#sec:filtering_files), relative to the module directory, applied to all targets.
- **`excludedTests`:** Gradle [test filter syntax](https://docs.gradle.org/current/userguide/java_testing.html#test_filtering), applied to all targets. Start each pattern with a package name or `*.` so Kotlin/Native can match it. For nested classes, use `*` between class names (for example, `com.example.CsvTest*Large.readsManyRows`). Exclude the whole class for Kotest specs, and for JUnit `@Nested` classes on Gradle 9.3.0.
- **`excludedCalls`:** Qualified names (`*` matches any text including dots), also matching overrides. Include the package for extension functions (`kotlin.collections.sort`), the object name for companion methods (`com.example.Service.Companion.audit`), and the underlying type name for typealiases (`java.lang.StringBuilder` on the JVM). Arguments are still mutated.
- **`failFast`:** Stops mutant runs at the first failure; the baseline still runs all selected tests.
- **`selectRelevantTests`:** Off by default. Tries the test classes or specs attributed to each mutant by Kotlin IR scope instrumentation on all supported targets. Use it for suites whose classes or specs can run independently, because shared state, fixtures, or execution order can change outcomes when tests are omitted. Every scope open on any thread counts as an owner, so parallel or suspended tests can expand the selection. Komutant falls back to the full suite when attribution is missing, ambiguous, or inconclusive; see [how mutants are tested](docs/mutations.md#how-mutants-are-tested) for the verification and timeout rules.
- **`failOnSurvivors`:** Off by default. Fails `testMutant` after writing both reports if any selected target reports a `SURVIVED` mutant.

### Suppress mutants on a line

To silence an equivalent or intentionally untested mutant, put a comment before its line:

```kotlin
// komutant: disable-next-line
if (cache.size > SOFT_LIMIT) cache.trim()

// komutant: disable-next-line boundary, arithmetic
val expired = now - createdAt >= ttl
```

The comment suppresses the mutants that start on the next line with code: all of them, or only those of the listed [mutation operators](docs/mutations.md#mutation-operators-at-a-glance). `planMutant`, `testMutant`, `report.json`, and `plan.json` show how many mutants were suppressed. An unknown mutation operator ID or other text after `// komutant:` fails both tasks. See [suppression comments](docs/mutations.md#suppression-comments) for the rules.

### Choose a test task

Set `testTasks` to run a different suite or a different set of tests for a target. For example, in a Kotlin/JVM module with an `integrationTest` task:

```kotlin
komutant {
    testTasks.put("jvm", "integrationTest")
}
```

In a multiplatform module, use the declared target name, such as `testTasks.put("desktop", "desktopIntegrationTest")` for `jvm("desktop")`. Use `android` for Android KMP host tests. Each entry selects one existing task by its exact name in the same module. Targets without an entry use their default task, such as `test` in Kotlin/JVM modules and `<target>Test` for multiplatform JVM targets.

To switch suites for a single run, read the task name from a Gradle property of your own:

```kotlin
komutant {
    providers.gradleProperty("mutationTestTask").orNull?.let { testTasks.put("jvm", it) }
}
```

`planMutant` runs the selected task for its baseline. `testMutant` runs it for the baseline, each reached mutant, and the final baseline when needed. The task keeps its test inputs, filters, and dependencies, with `excludedTests` applied to its existing filters. Test tasks that it depends on also run, [without `excludedTests`](docs/mutations.md#how-mutants-are-tested). Configure the task to run against the selected target's `main` outputs. Add `implementation(project())` for an additional JVM Test Suite, or use `associateWith(main)` for a KMP JVM test compilation.

| Target | Task to select |
| --- | --- |
| JVM | A Gradle `Test` task with the target's production code on its runtime classpath. |
| Native | A test task for the same Native target and execution environment, with the target's production code linked into its test binary. See the [KMP sample](samples/kmp/build.gradle.kts) for an additional binary. |
| JS, Wasm JS, Wasm WASI | A `KotlinJsTest` task for the same target, using its supported Node.js or Wasmtime runner. The [web sample](samples/web/build.gradle.kts) selects a test run with its own filter. |
| Android KMP | A Gradle `Test` task using the Android host test outputs. Enable host tests in the Android configuration before selecting an additional task. See the [Android sample](samples/android/build.gradle.kts). |

### Command-line options

| Flag | Purpose |
| --- | --- |
| `-Pkomutant.targets=<names>` | Override `platforms` with comma-separated target names (e.g. `jvm,macosArm64`). |
| `-Pkomutant.diffBase=<ref>` | Mutate only the Kotlin lines changed since the merge base with `<ref>`, including uncommitted and untracked files. Fails if history to the merge base is missing; in GitHub Actions, set `fetch-depth: 0` on `actions/checkout`. |
| `-Pkomutant.diffScope=<line\|file>` | With `diffBase`, `line` (default) runs the mutants whose lines overlap a changed line, and `file` runs all mutants in added, modified, or renamed files. In `line` scope, the lines directly before and after deleted lines count as changed, all lines of a new file count, and a renamed file counts only its edited lines. |
| `-Pkomutant.failFast=<true\|false>` | Override `failFast` for a single run. |
| `-Pkomutant.failOnSurvivors=<true\|false>` | Override `failOnSurvivors` for a single run. |
| `-Pkomutant.baselineTimeoutSeconds=<sec>` | Override the baseline timeout (default: `900`). |
| `-Pkomutant.selectRelevantTests=<true\|false>` | Override test selection (default: `false`). |
| `-Pkomutant.timeoutSeconds=<sec>` | Fixed timeout before and after reaching the mutation (default: `3 × baseline + 10s` after reaching the mutation; `180s` or longer before). Compile, link, and Kotlin/Native toolchain downloads have no limit. |

## Reports

`report.html` lists each mutant with its status per target. `report.json` follows [`schemas/report-v1.schema.json`](schemas/report-v1.schema.json). `plan.json` follows [`schemas/plan-v1.schema.json`](schemas/plan-v1.schema.json).

| Status | Meaning |
| --- | --- |
| `KILLED` | At least one test failed, or the test process crashed after reaching the mutation. |
| `SURVIVED` | All tests passed. |
| `NO_COVERAGE` | The baseline never reached a state where the mutation could change behavior. This is reachability, not line coverage; see [reached mutants](docs/mutations.md#reached-mutants). |
| `TIMEOUT` | Exceeded the time limit after reaching the mutation (counts as detection). |
| `ERROR` | Baseline failed, Gradle failed outside tests, the mutant list changed, or run data was invalid. See `build/komutant/<target>/`. |
| `ABSENT` | Not present in this target's manifest (`report.html` only). |

The task fails if the preparation build or manifest fails, either baseline fails, any mutant ends in `ERROR`, or a mutant survives while `failOnSurvivors` is enabled. See [docs/mutations.md](docs/mutations.md#how-mutants-are-tested) for execution flow and [status precedence](docs/mutations.md#status).

## Samples

- [KMP (`jvm`, `macosArm64`, `linuxX64`)](samples/kmp/README.md): `./gradlew testMutant`
- [Web sample](samples/web): `./gradlew publishLocalPlugins`, then `./gradlew -p samples/web testMutant`
- [Android host tests](samples/android/README.md): `./gradlew testMutantAndroid`
- [Apple simulators](samples/ios/README.md): `./gradlew testMutantIos`
- [Testing frameworks](samples/testing-frameworks/README.md): JUnit 4, JUnit 5, Kotest, `kotlin.test`, and TestNG on the JVM

## Limitations

- Run one `testMutant` or `planMutant` at a time per checkout, and avoid editing the module while it runs.

## License

[MIT](LICENSE)
