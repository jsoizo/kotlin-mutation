package com.jsoizo.komutant.execution

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.configuration.RunPolicy
import com.jsoizo.komutant.contract.MutationManifest
import com.jsoizo.komutant.protocol.BUILD_TASK
import com.jsoizo.komutant.protocol.BaselineRecording
import com.jsoizo.komutant.protocol.MutationFiles
import com.jsoizo.komutant.protocol.RunMode
import com.jsoizo.komutant.protocol.TimeLimit
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.ManifestFile
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.MutantResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.result.TestExecution
import com.jsoizo.komutant.result.TestResultFiles
import com.jsoizo.komutant.result.buildErrors
import com.jsoizo.komutant.result.describe
import com.jsoizo.komutant.result.evaluateBaseline
import com.jsoizo.komutant.result.evaluateCompletedTestRun
import com.jsoizo.komutant.result.evaluateMutant
import com.jsoizo.komutant.result.fallbackReason
import com.jsoizo.komutant.result.readManifest
import com.jsoizo.komutant.result.readTestHits
import com.jsoizo.komutant.result.readTestResults
import com.jsoizo.komutant.result.readTestTimes
import com.jsoizo.komutant.result.reportMessage
import com.jsoizo.komutant.result.selectTests
import com.jsoizo.komutant.result.skippedMutationsWarning
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue
import org.gradle.api.logging.Logging

private const val SECONDS_TO_REACH_MUTANT = 180

internal fun mutantTimeLimit(fixedSeconds: Int?, baseline: Duration): TimeLimit {
    if (fixedSeconds != null) return TimeLimit(fixedSeconds, fixedSeconds)
    val seconds = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10
    return TimeLimit(maxOf(SECONDS_TO_REACH_MUTANT, seconds), seconds)
}

internal class MutationRunner(
    private val gradleCommand: GradleCommand,
    instrumentedBuild: File,
    private val output: File,
    private val policy: RunPolicy,
    private val changedLines: ChangedLines?,
    private val warn: (String) -> Unit = Logging.getLogger(MutationRunner::class.java)::warn,
) {
    private val settings = gradleCommand.settings
    private val target = settings.target.name
    private val buildTaskPath = settings.taskPath(BUILD_TASK)
    private val testTaskPath = settings.taskPath(settings.target.testTask)
    private val files = MutationFiles(instrumentedBuild, target)
    private val logDirectory = output.resolve(target)

    fun plan(): TargetPlan = preparePlan(BaselineRecording.TEST_TIMES)

    private fun preparePlan(recording: BaselineRecording?): TargetPlan {
        Files.deleteIfExists(files.manifest.toPath())
        val log = logDirectory.resolve("build.log")
        prepare(log)?.let {
            return it
        }
        return when (val file = readManifest(files.manifest)) {
            is ManifestFile.Invalid -> TargetOutcome.ManifestUnavailable(file.summary, file.cause, reportPath(log))
            is ManifestFile.Valid -> {
                file.manifest.skippedMutationsWarning(target, changedLines)?.let(warn)
                val (baseline, duration) =
                    measureTimedValue {
                        runBaseline(file.manifest, "baseline", recording)
                    }
                when (baseline) {
                    is BaselineResult.Passed -> TargetPlan.Executable(file.manifest, baseline, duration, changedLines)
                    is BaselineResult.Failed -> TargetPlan.BaselineFailed(file.manifest, baseline, changedLines)
                }
            }
        }
    }

    fun run(): TargetResult =
        when (val plan = preparePlan(BaselineRecording.TEST_HITS.takeIf { settings.selectRelevantTests })) {
            is TargetOutcome.ManifestUnavailable -> plan
            is TargetPlan.BaselineFailed -> plan.toResult()
            is TargetPlan.Executable -> runMutants(plan)
        }

    private fun runMutants(plan: TargetPlan.Executable): TargetResult.ManifestLoaded {
        val (manifest, baseline, baselineDuration) = plan
        val mutantLimit = mutantTimeLimit(policy.fixedMutantTimeoutSeconds, baselineDuration)
        val mutants =
            plan.mutations.map { (id, mutation) ->
                val outcome =
                    if (id in plan.mutationsToRun) runMutant(manifest, baseline, id, mutantLimit)
                    else MutantOutcome.NotReached
                MutantResult(id, mutation, outcome)
            }
        val detected = mutants.any { it.outcome is MutantOutcome.Killed || it.outcome is MutantOutcome.Timeout }
        val finalBaseline = if (detected) runBaseline(manifest, "final-baseline") else null
        return TargetResult.ManifestLoaded(
            baseline,
            mutants,
            manifest.skippedSources,
            manifest.unmatchedIncludes,
            plan.suppressedCount,
            finalBaseline,
        )
    }

    private fun runMutant(
        manifest: MutationManifest,
        baseline: BaselineResult.Passed,
        id: Int,
        limit: TimeLimit,
    ): MutantOutcome {
        val failFast = policy.failFast
        val selection = baseline.selectTests(id)
        if (selection != null) {
            val log = Logging.getLogger(MutationRunner::class.java)
            log.info("Mutant $id: running selected tests ${selection.classes.sorted()}")
            val run = runTests(RunMode.Mutant(id, limit, failFast, selection.classes), "$id-selected")
            val unchanged = mutantListUnchanged(manifest)
            val hits = run.hits.orEmpty()
            val fallback = if (unchanged && hits.all { it == id }) selection.fallbackReason(run, id, failFast) else null
            if (fallback == null) {
                return evaluateMutant(run, baseline, id, unchanged, failFast, selection.expected)
            }
            log.info("Mutant $id: running the full suite after ${run.log}: $fallback")
        }
        val run = runTests(RunMode.Mutant(id, limit, failFast), "$id")
        return evaluateMutant(run, baseline, id, mutantListUnchanged(manifest), failFast)
    }

    private fun runBaseline(
        manifest: MutationManifest,
        logName: String,
        recording: BaselineRecording? = null,
    ): BaselineResult {
        val run = runTests(RunMode.Baseline(policy.baselineTimeoutSeconds, recording), logName)
        return evaluateBaseline(run, manifest.mutations.map { it.id }.toSet(), mutantListUnchanged(manifest))
    }

    private fun mutantListUnchanged(manifest: MutationManifest): Boolean =
        when (val file = readManifest(files.manifest)) {
            is ManifestFile.Invalid -> false
            is ManifestFile.Valid -> file.manifest.mutations == manifest.mutations
        }

    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): TargetOutcome.ManifestUnavailable? {
        fun failure(cause: String, buildErrors: List<String> = emptyList()) =
            TargetOutcome.ManifestUnavailable(
                "Could not load the mutation manifest because the preparation build failed.",
                cause,
                reportPath(log),
                buildErrors,
            )
        return try {
            runGradle(gradleCommand, listOf(buildTaskPath), log, RunMode.Preparation) { run, _ ->
                when (run) {
                    is GradleRun.Completed ->
                        if (run.exitCode == 0) null else failure("Gradle exited with ${run.exitCode}", buildErrors(log))
                    is GradleRun.TimedOut -> failure(Reason.TimedOut(run.seconds).describe())
                }
            }
        } catch (error: IOException) {
            failure(error.reportMessage())
        }
    }

    private fun runTests(mode: RunMode.Tests, logName: String): TestExecution {
        val log = logDirectory.resolve("$logName.log")
        val testClasses = (mode as? RunMode.Mutant)?.testClasses.orEmpty()
        val arguments = listOf(testTaskPath, "--rerun") + testClasses.sorted().flatMap { listOf("--tests", it) }
        return try {
            runGradle(gradleCommand, arguments, log, mode) { run, invocation ->
                val execution =
                    when (run) {
                        is GradleRun.TimedOut -> TestExecution.Timeout(reportPath(log), run.hits, run.seconds)
                        is GradleRun.Completed ->
                            when (val file = readTestResults(invocation.testResults, mode.failFast)) {
                                is TestResultFiles.Invalid ->
                                    TestExecution.Error(reportPath(log), Reason.RunUnreadable(file.message), run.hits)
                                is TestResultFiles.Valid ->
                                    evaluateCompletedTestRun(
                                        run.exitCode,
                                        file.results,
                                        invocation.testRunFailure.exists(),
                                        run.hits,
                                        reportPath(log),
                                    )
                            }
                    }
                if (execution !is TestExecution.Passed || mode !is RunMode.Baseline) execution
                else
                    when (mode.recording) {
                        BaselineRecording.TEST_TIMES -> execution.copy(testTimes = readTestTimes(invocation.testTimes))
                        BaselineRecording.TEST_HITS ->
                            execution.copy(testClassesByHit = readTestHits(invocation.testHits))
                        null -> execution
                    }
            }
        } catch (error: IOException) {
            TestExecution.Error(reportPath(log), Reason.RunUnreadable(error.reportMessage()))
        }
    }
}
