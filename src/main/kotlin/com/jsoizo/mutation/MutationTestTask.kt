package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.internal.testing.KotlinTestRunnerListener
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.io.File
import java.nio.file.Path

internal fun AbstractTestTask.configureMutationTest(files: MutationFiles, excludedTests: Set<String>) {
    reports.junitXml.required.set(true)
    reports.junitXml.outputLocation.set(files.testResults)
    ignoreFailures = false
    excludedTests.forEach { filter.excludeTestsMatching(it) }
    val failureRecorder = TestRunFailureRecorder(files.testRunFailure)
    addTestListener(failureRecorder)
    val environment = mapOf(
        ACTIVE_ID_ENV to project.providers.gradleProperty(ACTIVE_ID_PROPERTY).get(),
        HITS_ENV to project.providers.gradleProperty(HITS_PROPERTY).get(),
    )
    inputs.properties(environment)
    val failFast = project.providers.gradleProperty(FAIL_FAST_PROPERTY).orNull.toBoolean()
    when (this) {
        is Test -> configureJvmMutationTest(environment, failFast)
        is KotlinNativeTest -> configureNativeMutationTest(environment, failFast, failureRecorder)
        else -> throw GradleException("Unsupported test task: $path")
    }
}

private fun Test.configureJvmMutationTest(settings: Map<String, String>, failFast: Boolean) {
    if (failFast) this.failFast = true
    environment(settings)
    // JVM arguments survive a doFirst action that calls setEnvironment.
    jvmArgumentProviders.add(
        CommandLineArgumentProvider { settings.map { (key, value) -> "-D$key=$value" } },
    )
    // Test JVMs wait up to 2 minutes for the lock of Kover's result file, for example if a stopped JVM left it behind.
    project.gradle.taskGraph.whenReady {
        jvmArgumentProviders.removeIf { it.javaClass.name.startsWith("kotlinx.kover.") }
    }
}

private fun KotlinNativeTest.configureNativeMutationTest(
    settings: Map<String, String>,
    failFast: Boolean,
    failureRecorder: TestRunFailureRecorder,
) {
    settings.forEach { (key, value) -> environment(key, value) }
    addRunListener(failureRecorder)
    if (failFast) addTestListener(NativeFailFast(Path.of(settings.getValue(HITS_ENV))))
    doLast {
        if (settings.any { (key, value) -> environment[key] != value }) {
            throw GradleException(
                "The environment of $path was replaced, so the tests ran without the mutation settings. " +
                    "Add variables with environment(name, value) instead of replacing the whole environment.",
            )
        }
    }
}

private class TestRunFailureRecorder(private val marker: File) : TestListener, KotlinTestRunnerListener {
    override fun beforeSuite(suite: TestDescriptor) {
        // A timed-out run that is still being cancelled can record its failure after the runner has cleared the marker
        if (suite.parent == null) marker.delete()
    }

    override fun beforeTest(testDescriptor: TestDescriptor) = Unit
    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null && result.resultType == TestResult.ResultType.FAILURE) record()
    }

    // On Kotlin/Native, the root suite succeeds if the process crashes outside a test, such as in @AfterClass
    override fun runningFailure(failure: Error) = record()

    private fun record() {
        marker.parentFile.mkdirs()
        marker.createNewFile()
    }
}

/** Kotlin/Native test tasks do not support Gradle's `failFast` ([KT-32108](https://youtrack.jetbrains.com/issue/KT-32108)). */
private class NativeFailFast(private val hits: Path) : TestListener {
    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun afterSuite(suite: TestDescriptor, result: TestResult) = Unit
    override fun beforeTest(testDescriptor: TestDescriptor) = Unit

    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {
        if (result.resultType == TestResult.ResultType.FAILURE) stopTestProcesses(hits)
    }
}
