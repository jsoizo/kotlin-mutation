package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue

private const val BASELINE_TIMEOUT_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner(
    target: String,
    private val instrumentedBuild: File,
    private val output: File,
    private val gradleCommand: List<String>,
    private val buildTaskPath: String,
    private val testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
) {
    private val manifestFile = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val resultsDirectory = instrumentedBuild.resolve("test-results/${target}Test").toPath()
    private val logDirectory = output.resolve(target)

    fun run(): TargetResult {
        Files.deleteIfExists(manifestFile)
        val log = logDirectory.resolve("build.log")
        prepare(log)?.let {
            return TargetResult.Unmeasured(
                it, "Could not load the mutation manifest because the preparation build failed.",
            )
        }
        val manifest = try {
            readManifest()
        } catch (error: Exception) {
            val manifestError = when (error) {
                is NoSuchFileException -> "The mutation manifest file is missing."
                is IOException -> "The mutation manifest file could not be read."
                is IllegalArgumentException -> "The mutation manifest file is invalid."
                else -> throw error
            }
            return TargetResult.Unmeasured(
                BaselineResult.Error("invalid manifest: ${error.reportMessage()}", reportPath(log)), manifestError,
            )
        }
        val sites = manifest.mutations.sortedBy { it.id }
        fun sitesUnchanged(): Boolean = try {
            readManifest().mutations == manifest.mutations
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException) throw error
            false
        }

        val (baselineRun, baselineDuration) = measureTimedValue {
            runTests(activeId = 0, timeoutSeconds = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS)
        }
        val mutantTimeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val baseline = evaluateBaseline(baselineRun, sites.mapTo(mutableSetOf()) { it.id }, sitesUnchanged())
        val outcomes = sites.map { site ->
            val verdict = when {
                baseline !is BaselineResult.Passed -> MutationVerdict.Error("baseline did not pass")
                site.id !in baseline.hits -> MutationVerdict.NoCoverage
                else -> {
                    val run = runTests(site.id, mutantTimeout)
                    evaluateMutant(run, baseline, site.id, sitesUnchanged())
                }
            }
            MutantResult(site, verdict)
        }
        return TargetResult.Measured(baseline, outcomes, manifest.skippedSources)
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(manifestFile))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): BaselineResult.Error? = try {
        val exitCode = runGradle(gradleCommand + buildTaskPath, instrumentedBuild, log, 0, null).exitCode
        if (exitCode == 0) {
            null
        } else {
            BaselineResult.Error("preparation build failed: Gradle exited with $exitCode", reportPath(log))
        }
    } catch (error: IOException) {
        BaselineResult.Error("preparation build could not run: ${error.reportMessage()}", reportPath(log))
    }

    private fun runTests(activeId: Int, timeoutSeconds: Int): TestExecution {
        val log = logDirectory.resolve("$activeId.log")
        return try {
            deleteTestResults(resultsDirectory)
            val (exitCode, hits) =
                runGradle(gradleCommand + listOf(testTaskPath, "--rerun"), instrumentedBuild, log, activeId, timeoutSeconds)
            if (exitCode == null) return TestExecution.Timeout(reportPath(log), hits, timeoutSeconds)

            val testResults = readTestResults(resultsDirectory)
            val testTaskFailed = exitCode == 1 && testResults.failedTests.isEmpty() && reportsTaskFailure(log)
            evaluateCompletedTestRun(exitCode, testResults, testTaskFailed, hits, reportPath(log))
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestExecution.Error(reportPath(log), error.reportMessage())
        }
    }

    private fun reportsTaskFailure(log: File): Boolean =
        log.useLines { lines -> lines.any { "Execution failed for task '$testTaskPath'" in it } }
}
