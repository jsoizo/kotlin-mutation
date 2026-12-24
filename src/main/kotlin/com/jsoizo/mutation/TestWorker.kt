package com.jsoizo.mutation

import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal data class TestRun(val execution: TestExecution, val duration: Duration, val classDurations: Map<String, Duration>)

/** Runs the tests in Gradle builds, one build at a time. */
internal class TestWorker(
    private val command: List<String>,
    private val runs: File,
    private val logs: File,
    private val output: File,
    private val stuckTaskSeconds: Int,
    private val stuckBuildSeconds: Int,
) {
    tailrec fun runTests(
        ids: List<Int>,
        limitSeconds: Int,
        excludedTests: List<Set<String>>,
        logDirectory: String = ".",
        completed: Map<Int, TestRun> = emptyMap(),
    ): Map<Int, TestRun> {
        if (ids.isEmpty()) return completed
        // The daemon of a stopped build can still write to its own directory
        val files = TestBuildFiles(runs.resolve("${ids.first()}"))
        val logs = logs.resolve(logDirectory).normalize()
        val log = logs.resolve("build-${ids.first()}.log")
        val failure = runBuild(files, TestRequest(ids, limitSeconds, excludedTests, logs.absolutePath), log)
        val (finished, unfinished) = ids.partition { files.run(it).outcome() != null }
        // One mutant can take down the whole build, so the next build continues without it
        val interrupted = unfinished.filter { files.run(it).startedMillis() != null }
        val stopped = if (interrupted.isEmpty() && finished.isEmpty()) unfinished else interrupted
        val stoppedRuns = stopped.associateWith { id ->
            val execution = when {
                failure != null -> TestExecution.Error(log.reportPath(), failure)
                id in interrupted -> TestExecution.Timeout(log.reportPath(), files.run(id).reachedMutants(), limitSeconds)
                else -> TestExecution.Error(log.reportPath(), "Gradle did not start the tests within ${stuckBuildSeconds}s")
            }
            TestRun(execution, Duration.ZERO, emptyMap())
        }
        val finishedRuns = finished.associateWith { readRun(it, files.run(it), limitSeconds, logs.resolve("$it.log")) }
        val rest = unfinished - stopped.toSet()
        return runTests(rest, limitSeconds, excludedTests, logDirectory, completed + finishedRuns + stoppedRuns)
    }

    /** Returns why the build ended before it finished every run, or null if it got stuck and was stopped. */
    private fun runBuild(files: TestBuildFiles, request: TestRequest, log: File): String? = try {
        files.writeRequest(request)
        val buildStarted = System.currentTimeMillis()
        val runs = request.ids.map(files::run)
        val exitCode = runGradle(command + "-P$TESTS_PROPERTY=${files.directory.absolutePath}", log, files.directory) {
            val testsStarted = runs.firstOrNull { it.finishedMillis() == null }?.startedMillis()
            val (since, allowedSeconds) = if (testsStarted != null) {
                testsStarted to request.limitSeconds + stuckTaskSeconds
            } else {
                (runs.mapNotNull { it.finishedMillis() }.maxOrNull() ?: buildStarted) to stuckBuildSeconds
            }
            System.currentTimeMillis() - since > allowedSeconds * 1000L
        }
        exitCode?.let { "Gradle exited with $it before the tests finished" }
    } catch (error: IOException) {
        error.reportMessage()
    }

    private fun readRun(id: Int, run: TestRunFiles, limitSeconds: Int, logFile: File): TestRun {
        val log = logFile.reportPath()
        val outcome = checkNotNull(run.outcome())
        val duration = outcome.millis.milliseconds
        val hits = run.reachedMutants()
        if (outcome.result == TestTaskResult.TIMED_OUT) {
            return TestRun(TestExecution.Timeout(log, hits, limitSeconds), duration, emptyMap())
        }
        return try {
            val results = readTestResults(run.results.toPath())
            val execution =
                evaluateCompletedTestRun(outcome.result == TestTaskResult.FAILED, results, outcome.testRunFailed, hits, log)
            TestRun(execution, duration, results.classDurations)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestRun(TestExecution.Error(log, error.reportMessage()), duration, emptyMap())
        }
    }

    // Reports are copied to other machines, for example as CI artifacts
    private fun File.reportPath(): String = relativeTo(output).invariantSeparatorsPath
}
