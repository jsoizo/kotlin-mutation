# Publish a release

1. Set the release number in `gradle/libs.versions.toml`.
2. Publish a GitHub release with that exact tag, for example `0.1.0`.

The [release workflow](../.github/workflows/release.yml) runs CI, including the macOS Arm64 jobs, and checks both local publications. It then publishes the signed compiler plugins to Maven Central. After they are available there, it publishes the Gradle plugin to the Plugin Portal.

If the Plugin Portal job fails after the Maven Central job succeeds, rerun the failed job from the same workflow run.

## Secrets

The workflow needs these GitHub Actions environment secrets:

| Environment | Secrets |
| --- | --- |
| `maven-central` | `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `SIGNING_IN_MEMORY_KEY`, `SIGNING_IN_MEMORY_KEY_PASSWORD` (for a passphrase-protected key) |
| `gradle-plugin-portal` | `GRADLE_PUBLISH_KEY`, `GRADLE_PUBLISH_SECRET` |

## Check the publications locally

`./gradlew publishLocalPlugins` publishes the Gradle plugin and its marker to `build/repo`, and the compiler plugins to `build/compiler-repo`. `./gradlew checkSample checkGradleIntegration -Pmutation.targets=jvm` runs the sample and the integration tests against those repositories.
