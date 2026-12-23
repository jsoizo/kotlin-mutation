# Gradle integration fixture

From the repository root, run `./gradlew checkGradleIntegration`. The task publishes the plugin to `build/repo` and runs `:shared:testMutant` in this fixture. It checks the JSON verdicts, Gradle property and environment forwarding, project isolation, verdicts when `jvmTest.doFirst` replaces the environment, and the exit code and report from a failing baseline. Use `--offline` after Gradle has cached the dependencies.

Child Gradle logs are in `integration-test/build/`. The most recent JSON report and its worker logs are in `integration-test/shared/build/mutation/`.

## Apple Silicon scenario

On Apple Silicon with the Kotlin/Native toolchain, run `./gradlew checkGradleIntegration -Pintegration.probe=cross-target`. It checks that `jvm` mutation testing works when `jvmTest` depends on `compileKotlinMacosArm64` ([#20](https://github.com/jsoizo/kotlin-mutation/issues/20)). The default task and CI skip this scenario.

## Open issue probes

To reproduce an open issue, run `./gradlew checkGradleIntegration -Pintegration.probe=<name>`. Each probe checks the intended behavior and currently fails. The default task runs without these probes.

| Probe | Expected behavior | Issue |
| --- | --- | --- |
| `post-test-failure` | A `jvmTest.doLast` failure after all tests pass reports `ERROR`. | [#19](https://github.com/jsoizo/kotlin-mutation/issues/19) |
| `timeout` | A timed-out mutant reports `TIMEOUT` and leaves an unrelated process running. | [#17](https://github.com/jsoizo/kotlin-mutation/issues/17) |
