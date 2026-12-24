package com.jsoizo.mutation

import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.time.TimedValue
import kotlin.time.measureTimedValue

/** The files in which a test build leaves its results. Builds that run at the same time need separate ones. */
internal class TestRunFiles(directory: File) {
    val failure = directory.resolve("failed")
    val results = directory.resolve("results")
    val binaryResults = directory.resolve("binary-results")
    val htmlReport = directory.resolve("html-report")
}

/** Runs the tests in Gradle builds, one build at a time. */
internal class TestWorker(
    val command: GradleCommand,
    private val testTaskPath: String,
    private val files: TestRunFiles,
    private val logs: File,
    private val output: File,
) {
    fun run(activeId: Int, limit: TimeLimit, logName: String = "$activeId"): TimedValue<TestExecution> = measureTimedValue {
        val logFile = logs.resolve("$logName.log")
        // Reports are copied to other machines, for example as CI artifacts
        val log = logFile.relativeTo(output).invariantSeparatorsPath
        try {
            deleteTestResults(files.results.toPath())
            Files.deleteIfExists(files.failure.toPath())
            when (val run = runGradle(command, listOf(testTaskPath, "--rerun"), logFile, activeId, limit)) {
                is GradleRun.TimedOut -> TestExecution.Timeout(log, run.hits, run.seconds)
                is GradleRun.Completed -> evaluateCompletedTestRun(
                    run.exitCode, readTestResults(files.results.toPath()), files.failure.exists(), run.hits, log,
                )
            }
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestExecution.Error(log, error.reportMessage())
        }
    }
}
