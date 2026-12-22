package com.jsoizo.mutation

import kotlinx.serialization.Serializable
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
    output: File,
    private val gradleCommand: List<String>,
    private val buildTaskPath: String,
    private val testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
) {
    private val manifest = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val resultsDirectory = instrumentedBuild.resolve("test-results/${target}Test").toPath()
    private val logDirectory = output.resolve(target)

    fun run(): TargetResult {
        Files.deleteIfExists(manifest)
        prepare()?.let {
            return TargetResult(
                it, emptyList(),
                manifestError = "Could not load the mutation manifest because the preparation build failed.",
            )
        }
        val (baselineRun, baselineDuration) = measureTimedValue {
            runTests(activeId = 0, timeoutSeconds = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS)
        }
        val mutantTimeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val sites = try {
            readManifest()
        } catch (error: Exception) {
            val manifestError = when (error) {
                is NoSuchFileException -> "The mutation manifest file is missing."
                is IOException -> "The mutation manifest file could not be read."
                is IllegalArgumentException -> "The mutation manifest file is invalid."
                else -> throw error
            }
            return TargetResult(evaluateBaseline(baselineRun, Result.failure(error)), emptyList(), manifestError)
        }
        fun sitesUnchanged(): Boolean = try {
            readManifest() == sites
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException) throw error
            false
        }

        val baseline = evaluateBaseline(baselineRun, Result.success(sites.mapTo(mutableSetOf()) { it.id }))
        val outcomes = sites.map { mutant ->
            val verdict = when {
                baseline !is BaselineResult.Passed -> MutationVerdict.Error("baseline did not pass")
                mutant.id !in baseline.hits -> MutationVerdict.NoCoverage
                else -> {
                    val run = runTests(mutant.id, mutantTimeout)
                    evaluateMutant(run, baseline, mutant.id, sitesUnchanged())
                }
            }
            Mutant(
                mutant.id, mutant.file, mutant.line, mutant.column, mutant.endLine, mutant.endColumn,
                mutant.mutatorName, mutant.original, mutant.replacement, verdict,
            )
        }
        return TargetResult(baseline, outcomes)
    }

    private fun readManifest(): List<MutationSite> {
        val sites = Json.decodeFromString<List<MutationSite>>(Files.readString(manifest))
        require(sites.distinctBy { it.id }.size == sites.size) { "duplicate mutant id" }
        return sites.sortedBy { it.id }
    }

    private fun prepare(): BaselineResult.Error? {
        val log = logDirectory.resolve("build.log")
        return try {
            val exitCode = runGradle(gradleCommand + buildTaskPath, instrumentedBuild, log, 0, null).exitCode
            if (exitCode == 0) {
                null
            } else {
                BaselineResult.Error("preparation build failed: Gradle exited with $exitCode", log.path)
            }
        } catch (error: IOException) {
            BaselineResult.Error("preparation build could not run: ${error.reportMessage()}", log.path)
        }
    }

    private fun runTests(activeId: Int, timeoutSeconds: Int): TestExecution {
        val log = logDirectory.resolve("$activeId.log")
        return try {
            deleteTestResults(resultsDirectory)
            val (exitCode, hits) =
                runGradle(gradleCommand + listOf(testTaskPath, "--rerun"), instrumentedBuild, log, activeId, timeoutSeconds)
            if (exitCode == null) return TestExecution.Timeout(log.path, hits, timeoutSeconds)

            val testResults = readTestResults(resultsDirectory)
            val testTaskFailed = exitCode == 1 && testResults.failedTests.isEmpty() && reportsTaskFailure(log)
            evaluateCompletedTestRun(exitCode, testResults, testTaskFailed, hits, log.path)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestExecution.Error(log.path, error.reportMessage())
        }
    }

    private fun reportsTaskFailure(log: File): Boolean =
        log.useLines { lines -> lines.any { "Execution failed for task '$testTaskPath'" in it } }

    @Serializable
    private data class MutationSite(
        val id: Int,
        val file: String,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
        val mutatorName: String,
        val original: String,
        val replacement: String,
    ) {
        init {
            require(listOf(id, line, column, endLine, endColumn).all { it > 0 }) { "mutant $id has a non-positive number" }
            require(listOf(file, mutatorName, original).none { it.isEmpty() }) { "mutant $id has an empty field" }
        }
    }
}
