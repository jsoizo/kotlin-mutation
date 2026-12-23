# Gradle integration fixture

From the repository root, run `./gradlew checkGradleIntegration`. The task publishes the plugin to `build/repo` and runs `:shared:testMutant` in this fixture. It checks the JSON verdicts, Gradle property and environment forwarding, project isolation, and the exit code and report from a failing baseline. Use `--offline` after Gradle has cached the dependencies.

Child Gradle logs are in `integration-test/build/`. The most recent JSON report and its worker logs are in `integration-test/shared/build/mutation/`.

## Open issue probes

To reproduce an open issue, run `./gradlew checkGradleIntegration -Pintegration.probe=<name>`. Each probe checks the intended behavior and currently fails. The default task runs without these probes.

| Probe | Expected behavior | Issue |
| --- | --- | --- |
| `reset-environment` | Replacing the environment in `jvmTest.doFirst` preserves mutation coverage. | [#18](https://github.com/jsoizo/kotlin-mutation/issues/18) |
| `post-test-failure` | A `jvmTest.doLast` failure after all tests pass reports `ERROR`. | [#19](https://github.com/jsoizo/kotlin-mutation/issues/19) |
| `cross-target` | A `jvmTest` dependency on `compileKotlinMacosArm64` compiles both targets. Run on Apple Silicon with the Kotlin/Native toolchain. | [#20](https://github.com/jsoizo/kotlin-mutation/issues/20) |
| `timeout` | A timed-out mutant reports `TIMEOUT` and leaves an unrelated process running. | [#17](https://github.com/jsoizo/kotlin-mutation/issues/17) |
