# Use the compiler plugin directly

Resolve `com.jsoizo:kotlin-mutation-compiler-<Kotlin major.minor>:<release>` from Maven Central. For a local build, run `./gradlew publishLocalPlugins` and resolve it from `build/compiler-repo`. For example, Kotlin 2.4.21 selects the `kotlin-mutation-compiler-2.4` artifact.

Extract the following Kotlin sources from the JAR into a directory under the build directory. Compile both sources with the code you want to instrument, in the same target compilation.

| Target | Entries under `com/jsoizo/mutation/runtime/` |
| --- | --- |
| JVM | `common.kt`, `jvm.kt` |
| macOS Arm64 | `common.kt`, `macosArm64.kt` |

Pass these options to the compiler, using absolute paths:

```text
-Xplugin=/path/to/compiler-plugin.jar
-P plugin:com.jsoizo.kotlin-mutation:manifest=/path/to/mutations.json
-P plugin:com.jsoizo.kotlin-mutation:sourceRoot=/path/to/project
-P plugin:com.jsoizo.kotlin-mutation:buildRoot=/path/to/project/build
```

`manifest` names the output file containing mutation IDs and source locations. The plugin uses `sourceRoot` to compute relative source paths and mutates no sources under `buildRoot`, such as generated code and the extracted runtime sources.

Set `KOTLIN_MUTATION_HITS` to an existing writable directory for every run. Without it, tests fail when they reach a mutation. Run the instrumented tests with `KOTLIN_MUTATION_ID=0` to collect coverage, or with a positive ID from the manifest to activate that mutation. See [Mutation specification](mutations.md) for the operators and result semantics.
