# Use the compiler plugin directly

Resolve `com.jsoizo:komutant-compiler-<Kotlin major.minor>:<release>` from Maven Central. For example, Kotlin 2.4.21 uses `komutant-compiler-2.4`. For local builds, run `./gradlew publishLocalPlugins` and resolve from `build/compiler-repo`.

Extract both runtime sources from the JAR into the build directory and compile them with the code under instrumentation in the same target compilation:

| Target | Entries under `com/jsoizo/komutant/runtime/` |
| --- | --- |
| JVM, Android host tests | `common.kt`, `jvm.kt` |
| Kotlin/JS and Kotlin/Wasm on Node.js (Kotlin 2.5 or later, Node.js 22.3 or later) | `common.kt`, `node.kt` |
| Linux x86-64, macOS Arm64, and simulators for iOS, tvOS, and watchOS | `common.kt`, `native.kt` |
| Windows x64 | `common.kt`, `mingw.kt` |
| Kotlin/Wasm WASI on Wasmtime (Kotlin 2.5 or later) | `common.kt`, `wasmWasi.kt` |

Pass absolute paths in the compiler options:

```text
-Xplugin=/path/to/compiler-plugin.jar
-P plugin:com.jsoizo.komutant:manifest=/path/to/mutations.json
-P plugin:com.jsoizo.komutant:sourceRoot=/path/to/project
-P plugin:com.jsoizo.komutant:buildRoot=/path/to/project/build
```

`manifest` names the output file for mutation IDs and locations. The plugin records source paths relative to `sourceRoot` and skips sources under `buildRoot`, including the extracted runtime. The Kotlin compiler splits `-P` values on commas, so encode commas as `%2C` and percent signs as `%25`. The optional filter options can be repeated. `operator` and `excludedOperator` take a [mutation operator](mutations.md#mutation-operators-at-a-glance) ID such as `boolean-literal`. `excludedCall`, `includedFile`, and `excludedFile` take the same patterns as the Gradle extension. See [`CompilerOption`](../contract/src/main/kotlin/com/jsoizo/komutant/contract/CompilerOption.kt).

Set `KOMUTANT_ID` to `0` to collect coverage or to a positive manifest ID to activate that mutant. Create a fresh writable directory for each run. Except on WASI, set `KOMUTANT_HITS` to its path. Without this setting, tests fail when they try to record a hit.

For test scope attribution, pass `-P plugin:com.jsoizo.komutant:testScope=true` to test compilations. A compilation using `testScope=true` does not need `manifest`, `sourceRoot`, or `buildRoot`, and ignores them if present, but rejects relative paths. The test compilation must include the runtime classpath from the main compilation. The plugin wraps source-declared functions with `enterScope(owner)` and `exitScope(owner)`; the runtime must be present when test code resolves the scope calls.

During a baseline attribution run, set `KOMUTANT_TEST_HITS` to a separate writable directory. The runtime appends `"$id\t$owner\t\n"` to `*.log` files for each active owner, or `"$id\t\t\n"` when no scope is active. On WASI, use the decimal descriptor of a preopened directory. Owner values are Gradle test-filter patterns, such as `probe.NestedJvmTest*Inner` or `probe.TopLevelTestKt`, with no trailing wildcard. On JVM and Native, a write failure creates `incomplete` in the journal directory.

On WASI, set `KOMUTANT_HITS` to the guest file descriptor of the preopened directory. For a Kotlin 2.5 test module, this command collects coverage with the hits directory as the first preopen (descriptor 3):

```sh
hits=$(mktemp -d)
wasmtime --dir "$hits::/komutant-hits" --env KOMUTANT_HITS=3 --env KOMUTANT_ID=0 \
  --invoke startUnitTests /path/to/tests.wasm startUnitTests
```

Use a host path without `::` for `$hits`. Wasmtime uses that separator between the host and guest paths. The final `startUnitTests` fills the argument slot that the Kotlin test runner skips before reading test filters.

Each entry in the manifest's `mutations` array contains a positive `id` and a `mutation` object with the source location, `mutatorName` (the mutation operator category), and `original` and `replacement` text. The runtime records a hit as an empty file named after the decimal mutation ID. For mutation operator behavior and reachability rules, see the [mutation specification](mutations.md).

If `?.`, `?:`, `&&`, or `||` was compiled to a form the plugin does not recognize, the plugin skips any mutation that depends on it and records the expression's `file`, `line`, and `column` in the manifest's `skippedMutations` array. The manifest omits `skippedMutations` when nothing was skipped.

The manifest's `suppressedMutations` array lists the mutations that [suppression comments](mutations.md#suppression-comments) removed, with the same fields as a `mutation` object. They have no ID. The manifest omits the array when nothing was suppressed. An invalid suppression comment is a compilation error.

## Compiler plugin ordering

A compiler plugin that runs before Komutant can remove source positions or copy code. This can cause missing mutants or unexpected `NO_COVERAGE` results. If this happens, consider using `-Xcompiler-plugin-order` to run Komutant before that plugin. Replace `other.plugin.id` with the ID the plugin registers with the Kotlin compiler.

In a Kotlin/JVM Gradle project, add the argument to the main Kotlin compile task.

```kotlin
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlin") {
    compilerOptions.freeCompilerArgs.add("-Xcompiler-plugin-order=com.jsoizo.komutant>other.plugin.id")
}
```

In a multiplatform project, configure the compile task for the affected target. Kotlin ignores the rule when either plugin is absent, so the same compile task configuration can be used for regular builds. If you invoke the compiler from a shell, quote the option so `>` is passed as part of the argument. See the [Kotlin compiler reference](https://kotlinlang.org/docs/compiler-reference.html#xcompiler-plugin-order-plugin-before-plugin-after) for the ordering rules.
