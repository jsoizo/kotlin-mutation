package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue

private const val BASELINE_TIMEOUT_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner {
    fun runTarget(
        target: String,
        instrumentedBuild: File,
        output: File,
        gradleCommand: List<String>,
        buildTaskPath: String,
        testTaskPath: String,
        timeoutSeconds: Int?,
    ): TargetResult {
        val manifest = instrumentedBuild.resolve("mutation/$target.json").toPath()
        val resultsDirectory = instrumentedBuild.resolve("test-results/${target}Test").toPath()
        val logDirectory = output.resolve(target)

        Files.deleteIfExists(manifest)
        prepare(gradleCommand + buildTaskPath, instrumentedBuild, logDirectory.resolve("build.log"))
            ?.let {
                return TargetResult(
                    it, emptyList(),
                    manifestError = "Could not load the mutation manifest because the preparation build failed.",
                )
            }
        val (baseline, baselineDuration) = measureTimedValue {
            runTests(
                gradleCommand, testTaskPath, instrumentedBuild, resultsDirectory, logDirectory, 0,
                timeoutSeconds ?: BASELINE_TIMEOUT_SECONDS,
            )
        }
        val mutantTimeout = timeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val sites = try {
            readManifest(manifest)
        } catch (error: Exception) {
            val manifestError = when (error) {
                is NoSuchFileException -> "The mutation manifest file is missing."
                is IOException -> "The mutation manifest file could not be read."
                is IllegalArgumentException -> "The mutation manifest file is invalid."
                else -> throw error
            }
            val outcome = if (baseline.outcome.status == Status.PASSED) {
                baseline.outcome.copy(status = Status.ERROR, reason = "invalid manifest: ${error.message}")
            } else baselineResult(baseline, emptyList())
            return TargetResult(outcome, emptyList(), manifestError)
        }
        fun sitesUnchanged(): Boolean = try {
            readManifest(manifest) == sites
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException) throw error
            false
        }

        val baselineOutcome = baselineResult(baseline, sites)
        val outcomes = sites.map { mutant ->
            val outcome = when {
                baselineOutcome.status != Status.PASSED -> Outcome(Status.ERROR, "baseline did not pass")
                mutant.id in baseline.hits -> {
                    val run = runTests(
                        gradleCommand, testTaskPath, instrumentedBuild, resultsDirectory, logDirectory, mutant.id,
                        mutantTimeout,
                    )
                    // Each Gradle run recompiles edited sources, which can give this ID to another mutation
                    val outcome = mutantResult(run, baseline, mutant.id)
                    if (sitesUnchanged()) outcome else outcome.copy(
                        status = Status.ERROR,
                        reason = joinReasons(outcome.reason, "mutation sites changed after the baseline"),
                    )
                }
                else -> Outcome(Status.NO_COVERAGE)
            }
            Mutant(
                mutant.id, mutant.file, mutant.line, mutant.column, mutant.endLine, mutant.endColumn,
                mutant.mutatorName, mutant.original, mutant.replacement,
                outcome.status, outcome.reason, outcome.log, outcome.failedTests,
            )
        }
        return TargetResult(baselineOutcome, outcomes)
    }

    private fun baselineResult(run: TestRun, sites: List<MutationSite>): Outcome = when {
        run.outcome.status == Status.FAILED ->
            run.outcome.copy(status = Status.ERROR, reason = run.outcome.reason ?: "baseline tests failed")
        run.outcome.status != Status.PASSED -> run.outcome
        !sites.map { it.id }.toSet().containsAll(run.hits) ->
            run.outcome.copy(status = Status.ERROR, reason = "baseline recorded hit IDs absent from manifest")
        else -> run.outcome
    }

    private fun readManifest(manifest: Path): List<MutationSite> {
        val sites = Json.decodeFromString<List<MutationSite>>(Files.readString(manifest))
        require(sites.distinctBy { it.id }.size == sites.size) { "duplicate mutant id" }
        return sites.sortedBy { it.id }
    }

    private fun prepare(command: List<String>, instrumentedBuild: File, log: File): Outcome? {
        val failure = Outcome(Status.ERROR, log = log.path)
        return try {
            val exitCode = runGradle(command, instrumentedBuild, log, 0, null).exitCode
            if (exitCode == 0) null else failure.copy(reason = "preparation build failed: Gradle exited with $exitCode")
        } catch (error: IOException) {
            failure.copy(reason = "preparation build could not run: ${error.message}")
        }
    }

    private fun runTests(
        command: List<String>,
        testTaskPath: String,
        instrumentedBuild: File,
        resultsDirectory: Path,
        logDirectory: File,
        activeId: Int,
        timeoutSeconds: Int,
    ): TestRun {
        val log = logDirectory.resolve("$activeId.log")
        val outcome = Outcome(Status.ERROR, log = log.path)
        return try {
            deleteTestResults(resultsDirectory)
            val (exitCode, hits) =
                runGradle(command + listOf(testTaskPath, "--rerun"), instrumentedBuild, log, activeId, timeoutSeconds)
            if (exitCode == null) {
                return TestRun(outcome.copy(status = Status.TIMEOUT, reason = "Gradle exceeded ${timeoutSeconds}s"), hits = hits)
            }
            val testResults = readTestResults(resultsDirectory)
            val failedTests = testResults.failedTests
            val result = when {
                exitCode == 1 && failedTests.isNotEmpty() -> outcome.copy(status = Status.FAILED, failedTests = failedTests)
                exitCode == 1 && reportsTaskFailure(log, testTaskPath) ->
                    outcome.copy(status = Status.FAILED, reason = "test task failed without reporting a failed test")
                exitCode != 0 || failedTests.isNotEmpty() ->
                    outcome.copy(reason = "Gradle exited with $exitCode, XML reported ${failedTests.size} failures")
                testResults.tests.keys.all { it.skipped } ->
                    outcome.copy(reason = "test result XML is missing or has no executed tests")
                else -> outcome.copy(status = Status.PASSED)
            }
            TestRun(result, testResults.tests, hits)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestRun(outcome.copy(reason = error.message))
        }
    }

    private fun reportsTaskFailure(log: File, taskPath: String): Boolean =
        log.useLines { lines -> lines.any { "Execution failed for task '$taskPath'" in it } }

    private fun mutantResult(run: TestRun, baseline: TestRun, activeId: Int): Outcome {
        val outcome = run.outcome
        val inventoryChange = "test inventory differs from baseline".takeIf { run.tests != baseline.tests }
        return when {
            outcome.status == Status.ERROR -> outcome
            run.hits != setOf(activeId) -> outcome.copy(
                status = Status.ERROR,
                reason = joinReasons(outcome.reason, "expected hit for $activeId, found ${run.hits.sorted()}"),
            )
            outcome.status == Status.TIMEOUT -> outcome
            else -> outcome.copy(
                status = if (outcome.status == Status.FAILED) Status.KILLED else Status.SURVIVED,
                reason = joinReasons(outcome.reason, inventoryChange),
            )
        }
    }

    private fun joinReasons(vararg reasons: String?): String? =
        reasons.filterNotNull().joinToString("; ").ifEmpty { null }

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

    private data class TestRun(
        val outcome: Outcome,
        val tests: Map<TestCase, Int> = emptyMap(),
        val hits: Set<Int> = emptySet(),
    )
}
