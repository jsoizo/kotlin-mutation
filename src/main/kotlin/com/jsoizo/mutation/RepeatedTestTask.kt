package com.jsoizo.mutation

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Task
import org.gradle.api.logging.StandardOutputListener
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.internal.testing.KotlinTestRunnerListener
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.io.File
import java.io.PrintWriter
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.measureTimedValue

internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

/** Runs the actions of [task] once per requested mutant, because starting a Gradle build for each one is slow. */
internal class RepeatedTestTask(private val task: AbstractTestTask, private val build: TestBuildFiles) {
    private val request = build.readRequest()
    private val actions = task.actions.toList()
    private val state = TestTaskState.of(task)
    private var environment = emptyMap<String, String>()
    private val failures = TestRunFailureRecorder()

    // Gradle does not allow a different location for each run
    private val results = build.directory.resolve("results")

    @Volatile
    private var log: PrintWriter? = null

    fun install() {
        task.reports.junitXml.required.set(true)
        task.reports.junitXml.outputLocation.set(results)
        task.reports.html.required.set(false)
        task.binaryResultsDirectory.set(build.directory.resolve("binary"))
        task.ignoreFailures = false
        // It would limit all runs together
        task.timeout.set(null as Duration?)
        when (task) {
            // Unlike the environment, these survive a doFirst action that calls setEnvironment
            is Test -> task.jvmArgumentProviders.add(
                CommandLineArgumentProvider { environment.map { (key, value) -> "-D$key=$value" } },
            )
            is KotlinNativeTest -> task.addRunListener(failures)
            else -> throw GradleException("Unsupported test task: ${task.path}")
        }
        val listener = StandardOutputListener { log?.append(it) }
        task.logging.addStandardOutputListener(listener)
        task.logging.addStandardErrorListener(listener)
        // If the task can run only once, the runner starts a new build for the other mutants
        val (ids, excludedTests) =
            if (state == null) request.ids.take(1) to listOf(emptySet()) else request.ids to request.excludedTests
        // The results of a Kotlin/Native test start with the name of the task
        val excludedParts = excludedTests.map { classes -> classes.map { it.removePrefix("${task.name}.") } }
        task.actions = listOf(
            Action<Task> {
                // Build scripts can still add patterns before the task starts
                val excludedByProject = task.filter.excludePatterns.toSet()
                val parts = excludedParts.map { excludedByProject + it }
                ids.forEach { run(it, parts) }
            },
        )
    }

    private fun run(id: Int, parts: List<Set<String>>) {
        val files = build.run(id)
        files.start()
        setEnvironment(mapOf(ACTIVE_ID_ENV to "$id", HITS_ENV to files.hits.absolutePath))
        failures.recorded = false
        File(request.logs, "$id.log").printWriter().use { writer ->
            log = writer
            val timedOut = AtomicBoolean()
            val (failure, duration) = measureTimedValue {
                stopTestsAfterLimit(timedOut) {
                    parts.withIndex().firstNotNullOfOrNull { (index, excluded) ->
                        runPart(excluded, files.results.resolve("$index"))
                    }
                }
            }
            log = null
            failure?.let { generateSequence(it, Throwable::cause).forEach(writer::println) }
            val result = when {
                timedOut.get() -> TestTaskResult.TIMED_OUT
                failure != null -> TestTaskResult.FAILED
                else -> TestTaskResult.PASSED
            }
            files.finish(TestRunOutcome(result, failures.recorded, duration.inWholeMilliseconds))
        }
    }

    private fun runPart(excluded: Set<String>, partResults: File): Throwable? {
        results.deleteRecursively()
        task.filter.setExcludePatterns(*excluded.toTypedArray())
        state?.restore()
        task.addTestListener(failures)
        val failure = runCatching {
            actions.forEach { it.execute(task) }
            checkEnvironment()
        }.exceptionOrNull()
        if (results.exists()) {
            Files.createDirectories(partResults.parentFile.toPath())
            Files.move(results.toPath(), partResults.toPath())
        }
        return failure
    }

    private fun setEnvironment(variables: Map<String, String>) {
        environment = variables
        when (task) {
            is Test -> task.environment(variables)
            is KotlinNativeTest -> variables.forEach { (key, value) -> task.environment(key, value) }
        }
    }

    private fun checkEnvironment() {
        if (task is KotlinNativeTest && environment.any { (key, value) -> task.environment[key] != value }) {
            throw GradleException(
                "The environment of ${task.path} was replaced, so the tests ran without the mutation settings. " +
                    "Add variables with environment(name, value) instead of replacing the whole environment.",
            )
        }
    }

    private fun <T> stopTestsAfterLimit(timedOut: AtomicBoolean, block: () -> T): T {
        val existing = childProcesses().map { it.pid() }.toSet()
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        // A test task can start another process after one was stopped, for example to retry
        watchdog.scheduleWithFixedDelay({
            timedOut.set(true)
            childProcesses().filter { it.pid() !in existing }.forEach { it.destroyForcibly() }
        }, request.limitSeconds.toLong(), 1, TimeUnit.SECONDS)
        try {
            return block()
        } finally {
            watchdog.shutdownNow()
            // Otherwise it could stop the test process of the next run
            watchdog.awaitTermination(1, TimeUnit.MINUTES)
        }
    }
}

private fun childProcesses(): List<ProcessHandle> = ProcessHandle.current().descendants().use { it.toList() }

private class TestRunFailureRecorder : TestListener, KotlinTestRunnerListener {
    @Volatile
    var recorded = false

    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun beforeTest(testDescriptor: TestDescriptor) = Unit
    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null && result.resultType == TestResult.ResultType.FAILURE) recorded = true
    }

    // On Kotlin/Native, the root suite succeeds if the process crashes outside a test, such as in @AfterClass
    override fun runningFailure(failure: Error) {
        recorded = true
    }
}
