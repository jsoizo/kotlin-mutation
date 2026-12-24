# Gradle integration fixture

From the repository root, run `./gradlew checkGradleIntegration`. The task publishes the plugin to `build/repo` and runs `:shared:testMutant` in this fixture. It checks the JSON verdicts, Gradle property and environment forwarding, project isolation, verdicts when `jvmTest.doFirst` replaces the environment, the exit code and report from a failing baseline, that a mutation timeout leaves an unrelated process running, that JUnit 4 tests and test listeners work for every mutation, that two workers share the mutations, that a slow test class runs only if the others pass, and that a test process crash is `KILLED` while a `jvmTest.doLast` failure after all tests pass is `ERROR`. Use `--offline` after Gradle has cached the dependencies.

Child Gradle logs are in `integration-test/build/`. The most recent JSON report and its worker logs are in `integration-test/shared/build/mutation/`.

## Apple Silicon scenario

On Apple Silicon with the Kotlin/Native toolchain, run `./gradlew checkGradleIntegration -Pintegration.probe=cross-target`. It checks that `jvm` mutation testing works when `jvmTest` depends on `compileKotlinMacosArm64` ([#20](https://github.com/jsoizo/kotlin-mutation/issues/20)). The default task and CI skip this scenario.
