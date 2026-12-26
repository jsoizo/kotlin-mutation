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
    instrumentedBuild: File,
    private val output: File,
    private val gradleCommand: GradleCommand,
    private val buildTaskPath: String,
    private val testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
    private val failFast: Boolean,
) {
    private val files = MutationFiles(instrumentedBuild, target)
    private val logDirectory = output.resolve(target)

    fun run(): TargetResult {
        Files.deleteIfExists(files.manifest.toPath())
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
        return runMutants(manifest)
    }

    private fun runMutants(manifest: MutationManifest): TargetResult.ManifestLoaded {
        val sites = manifest.mutations.sortedBy { it.id }
        val baselineTimeout = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS
        val (baselineRun, baselineDuration) = measureTimedValue {
            runTests(activeId = 0, TimeLimit(baselineTimeout, baselineTimeout), failFast = false)
        }
        val mutantTimeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val mutantLimit = TimeLimit(maxOf(baselineTimeout, mutantTimeout), mutantTimeout)
        val ids = buildSet(sites.size) {
            sites.forEach { add(it.id) }
        }
        val baseline = evaluateBaseline(baselineRun, ids, sitesUnchanged(manifest))
        val outcomes = sites.map { site ->
            val verdict = when {
                baseline !is BaselineResult.Passed -> MutationVerdict.Error("baseline did not pass")
                site.id !in baseline.hits -> MutationVerdict.NoCoverage
                else -> {
                    val run = runTests(site.id, mutantLimit, failFast)
                    evaluateMutant(run, baseline, site.id, sitesUnchanged(manifest), failFast)
                }
            }
            MutantResult(site, verdict)
        }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }

    private fun sitesUnchanged(manifest: MutationManifest): Boolean = try {
        readManifest().mutations == manifest.mutations
    } catch (error: Exception) {
        if (error !is IOException && error !is IllegalArgumentException) throw error
        false
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(files.manifest.toPath()))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): String? = try {
        when (val run = runGradle(gradleCommand, listOf(buildTaskPath), log, 0, null)) {
            is GradleRun.Completed -> if (run.exitCode == 0) null else "Gradle exited with ${run.exitCode}"
            is GradleRun.TimedOut -> timeoutReason(run.seconds)
        }
    } catch (error: IOException) {
        error.reportMessage()
    }

    private fun runTests(activeId: Int, limit: TimeLimit, failFast: Boolean): TestExecution {
        val log = logDirectory.resolve("$activeId.log")
        val path = reportPath(log)
        val resultsDirectory = files.testResults.toPath()
        val testRunFailure = files.testRunFailure.toPath()
        // Passed even if false, because the child build also reads gradle.properties
        val arguments = listOf(testTaskPath, "--rerun", "-P$FAIL_FAST_PROPERTY=$failFast")
        return try {
            deleteTestResults(resultsDirectory)
            Files.deleteIfExists(testRunFailure)
            when (val run = runGradle(gradleCommand, arguments, log, activeId, limit)) {
                is GradleRun.TimedOut -> TestExecution.Timeout(path, run.hits, run.seconds)
                is GradleRun.Completed -> evaluateCompletedTestRun(
                    run.exitCode, readTestResults(resultsDirectory, failFast), Files.exists(testRunFailure), run.hits, path,
                )
            }
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestExecution.Error(path, error.reportMessage())
        }
    }
}
