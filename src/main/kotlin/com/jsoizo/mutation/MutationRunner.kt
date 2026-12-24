package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

private const val BASELINE_TIMEOUT_SECONDS = 180
private const val STUCK_TASK_SECONDS = 30
private const val STUCK_BUILD_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner(
    private val target: String,
    private val instrumentedBuild: File,
    private val output: File,
    private val gradleCommand: List<String>,
    private val buildTaskPath: String,
    private val testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
    private val stuckTaskSeconds: Int = STUCK_TASK_SECONDS,
    private val stuckBuildSeconds: Int = STUCK_BUILD_SECONDS,
) {
    private val manifestFile = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val runs = instrumentedBuild.resolve("mutation/runs/$target")
    private val logDirectory = output.resolve(target)

    fun run(): TargetResult {
        Files.deleteIfExists(manifestFile)
        runs.deleteRecursively()
        val log = logDirectory.resolve("build.log")
        prepare(log)?.let { cause ->
            return TargetResult.ManifestUnavailable(
                "Could not load the mutation manifest because the preparation build failed.", cause, reportPath(log),
            )
        }
        val manifest = try {
            readManifest()
        } catch (error: Exception) {
            val summary = when (error) {
                is NoSuchFileException -> "The mutation manifest file is missing."
                is IOException -> "The mutation manifest file could not be read."
                is IllegalArgumentException -> "The mutation manifest file is invalid."
                else -> throw error
            }
            return TargetResult.ManifestUnavailable(summary, error.reportMessage(), reportPath(log))
        }
        val sites = manifest.mutations.sortedBy { it.id }
        fun sitesUnchanged(): Boolean = try {
            readManifest().mutations == manifest.mutations
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException) throw error
            false
        }

        val baselineRun = runTests(listOf(BASELINE_ID), fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS).getValue(BASELINE_ID)
        val baseline = evaluateBaseline(baselineRun.execution, sites.mapTo(mutableSetOf()) { it.id }, sitesUnchanged())
        if (baseline !is BaselineResult.Passed) {
            val verdict = MutationVerdict.Error("baseline did not pass")
            return TargetResult.ManifestLoaded(baseline, sites.map { MutantResult(it, verdict) }, manifest.skippedSources)
        }

        val mutantRuns = runTests(
            sites.map { it.id }.filter { it in baseline.hits },
            fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineRun.duration),
        )
        val unchanged = sitesUnchanged()
        val outcomes = sites.map { site ->
            val run = mutantRuns[site.id]
            val verdict =
                if (run == null) MutationVerdict.NoCoverage else evaluateMutant(run.execution, baseline, site.id, unchanged)
            MutantResult(site, verdict)
        }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(manifestFile))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): String? = try {
        val exitCode = runGradle(gradleCommand + buildTaskPath, instrumentedBuild, log)
        if (exitCode == 0) null else "Gradle exited with $exitCode"
    } catch (error: IOException) {
        error.reportMessage()
    }

    private tailrec fun runTests(
        ids: List<Int>,
        limitSeconds: Int,
        completed: Map<Int, TestRun> = emptyMap(),
    ): Map<Int, TestRun> {
        if (ids.isEmpty()) return completed
        // The daemon of a stopped build can still write to its own directory
        val buildRuns = runs.resolve("${ids.first()}")
        fun files(id: Int) = TestRunFiles(buildRuns, id)
        val log = logDirectory.resolve("build-${ids.first()}.log")
        val failure = runTestBuild(ids, limitSeconds, buildRuns, log)
        val (finished, unfinished) = ids.partition { files(it).outcome() != null }
        // One mutant can take down the whole build, so the next build continues without it
        val interrupted = unfinished.filter { files(it).startedMillis() != null }
        val stopped = if (interrupted.isEmpty() && finished.isEmpty()) unfinished else interrupted
        val stoppedRuns = stopped.associateWith { id ->
            val execution = when {
                failure != null -> TestExecution.Error(reportPath(log), failure)
                id in interrupted -> TestExecution.Timeout(reportPath(log), files(id).reachedMutants(), limitSeconds)
                else -> TestExecution.Error(reportPath(log), "Gradle did not start the tests within ${stuckBuildSeconds}s")
            }
            TestRun(execution, Duration.ZERO)
        }
        val finishedRuns = finished.associateWith { readRun(it, files(it), limitSeconds) }
        return runTests(unfinished - stopped.toSet(), limitSeconds, completed + finishedRuns + stoppedRuns)
    }

    /** Returns why the build ended before it finished every run, or null if it got stuck and was stopped. */
    private fun runTestBuild(ids: List<Int>, limitSeconds: Int, buildRuns: File, log: File): String? {
        val files = ids.map { TestRunFiles(buildRuns, it) }
        val command = gradleCommand + listOf(
            testTaskPath, "--rerun", "-P$IDS_PROPERTY=${ids.joinToString(",")}", "-P$LIMIT_PROPERTY=$limitSeconds",
            "-P$RUNS_PROPERTY=${buildRuns.absolutePath}", "-P$LOGS_PROPERTY=${logDirectory.absolutePath}",
        )
        val buildStarted = System.currentTimeMillis()
        return try {
            val exitCode = runGradle(command, instrumentedBuild, log) {
                val testsStarted = files.firstOrNull { it.finishedMillis() == null }?.startedMillis()
                val (since, allowedSeconds) = if (testsStarted != null) {
                    testsStarted to limitSeconds + stuckTaskSeconds
                } else {
                    (files.mapNotNull { it.finishedMillis() }.maxOrNull() ?: buildStarted) to stuckBuildSeconds
                }
                System.currentTimeMillis() - since > allowedSeconds * 1000L
            }
            exitCode?.let { "Gradle exited with $it before the tests finished" }
        } catch (error: IOException) {
            error.reportMessage()
        }
    }

    private fun readRun(id: Int, files: TestRunFiles, limitSeconds: Int): TestRun {
        val log = reportPath(logDirectory.resolve("$id.log"))
        val outcome = checkNotNull(files.outcome())
        val hits = files.reachedMutants()
        val execution = if (outcome.result == TestTaskResult.TIMED_OUT) {
            TestExecution.Timeout(log, hits, limitSeconds)
        } else {
            try {
                val testResults = readTestResults(files.results.toPath())
                evaluateCompletedTestRun(outcome.result == TestTaskResult.FAILED, testResults, outcome.testRunFailed, hits, log)
            } catch (error: Exception) {
                if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
                TestExecution.Error(log, error.reportMessage())
            }
        }
        return TestRun(execution, outcome.millis.milliseconds)
    }
}

private data class TestRun(val execution: TestExecution, val duration: Duration)
