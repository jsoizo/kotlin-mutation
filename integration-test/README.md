# Gradle integration fixture

From the repository root, run `./gradlew checkGradleIntegration`. The task publishes the plugin to `build/repo` and runs `:shared:testMutant` in this fixture. It checks the JSON verdicts, Gradle property and environment forwarding, project isolation, verdicts when `jvmTest.doFirst` replaces the environment, the exit code and report from a failing baseline, that a mutation timeout leaves an unrelated process running, and that a test process crash is `KILLED` while a `jvmTest.doLast` failure after all tests pass is `ERROR`. The Kover scenario checks that the tests run without the Kover agent. The excluded tests scenario checks that an excluded test does not detect mutants. The fail-fast scenarios check that the tests stop at the first failure, and that `-Pmutation.failFast=false` overrides the build script. The JUnit 4 scenario checks that each mutant gets fresh test task settings. A failing finalizer must fail the baseline even when the tests pass. Further scenarios check that a mutant that prints without end is a `TIMEOUT` and does not stop the run, that the worker log explains a crashed Gradle daemon, and that worker builds follow the log level and `org.gradle.daemon=false`. Use `--offline` after Gradle has cached the dependencies.

Child Gradle logs are in `integration-test/build/`. The most recent JSON report and its worker logs are in `integration-test/shared/build/mutation/`.

## Apple Silicon scenario

On Apple Silicon with the Kotlin/Native toolchain, run `./gradlew checkGradleIntegration -Pintegration.probe=cross-target`. It checks that `jvm` mutation testing works when `jvmTest` depends on `compileKotlinMacosArm64` ([#20](https://github.com/jsoizo/kotlin-mutation/issues/20)). The default task and CI skip this scenario.
