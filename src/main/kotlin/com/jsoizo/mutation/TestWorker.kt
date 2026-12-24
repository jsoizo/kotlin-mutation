package com.jsoizo.mutation

import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/** The files that a worker build and the runner use to exchange the tests to skip and their results. */
internal class TestRunFiles(directory: File) {
    val excludedTests = directory.resolve("excluded-tests")
    val failure = directory.resolve("failed")
    val results = directory.resolve("results")
    val binaryResults = directory.resolve("binary-results")
    val htmlReport = directory.resolve("html-report")
}

internal data class TestPart(val excludedTests: Set<String>, val limit: TimeLimit)

internal data class TestRun(val execution: TestExecution, val duration: Duration, val classDurations: Map<String, Duration>)

/** Runs the tests in Gradle builds, one build at a time. */
internal class TestWorker(
    val command: GradleCommand,
    private val testTaskPath: String,
    private val files: TestRunFiles,
    private val logs: File,
    private val output: File,
) {
    /** Runs [parts] in order. A part that does not pass skips the parts after it. */
    fun run(activeId: Int, parts: List<TestPart>, logName: String = "$activeId"): List<TestRun> {
        val runs = mutableListOf<TestRun>()
        for ((index, part) in parts.withIndex()) {
            val run = run(activeId, part, logs.resolve(if (index == 0) "$logName.log" else "$logName-slow.log"))
            runs += run
            if (run.execution !is TestExecution.Passed) break
        }
        return runs
    }

    private fun run(activeId: Int, part: TestPart, logFile: File): TestRun {
        // Reports are copied to other machines, for example as CI artifacts
        val log = logFile.relativeTo(output).invariantSeparatorsPath
        val (result, duration) = measureTimedValue {
            try {
                deleteTestResults(files.results.toPath())
                Files.deleteIfExists(files.failure.toPath())
                Files.createDirectories(files.excludedTests.parentFile.toPath())
                files.excludedTests.writeText(part.excludedTests.joinToString("\n"))
                val (exitCode, hits) =
                    runGradle(command, listOf(testTaskPath, "--rerun"), logFile, activeId, part.limit)
                if (exitCode == null) {
                    val exceeded = with(part.limit) { if (activeId in hits) secondsAfterwards else secondsToReachMutant }
                    TestExecution.Timeout(log, hits, exceeded) to emptyMap()
                } else {
                    val results = readTestResults(files.results.toPath())
                    evaluateCompletedTestRun(exitCode, results, files.failure.exists(), hits, log) to results.classDurations
                }
            } catch (error: Exception) {
                if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
                TestExecution.Error(log, error.reportMessage()) to emptyMap()
            }
        }
        return TestRun(result.first, duration, result.second)
    }
}
