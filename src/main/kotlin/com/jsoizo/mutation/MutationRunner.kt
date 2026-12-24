package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

private const val BASELINE_TIMEOUT_SECONDS = 180
private const val STUCK_TASK_SECONDS = 30
private const val STUCK_BUILD_SECONDS = 180
private val ALL_TESTS = listOf(emptySet<String>())

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

/** Puts the slow test classes in a second part, because most mutants already fail in the first one. */
internal fun splitTests(duration: Duration, classDurations: Map<String, Duration>, mutants: Int): List<Set<String>> {
    val startup = duration - classDurations.values.sum()
    val (slow, fast) = classDurations.entries.partition { it.value > maxOf(startup, 1.seconds) }
    // The parts need a baseline of their own
    val savesTime = slow.map { it.value }.sum() * mutants > duration
    return if (fast.isEmpty() || !savesTime) ALL_TESTS else listOf(slow, fast).map { part -> part.map { it.key }.toSet() }
}

private fun Collection<Duration>.sum(): Duration = fold(Duration.ZERO, Duration::plus)

internal class MutationRunner(
    private val target: String,
    instrumentedBuild: File,
    private val output: File,
    private val gradleCommand: (projectCache: File) -> List<String>,
    private val buildTaskPath: String,
    private val testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
    private val workerCount: Int = 1,
    private val stuckTaskSeconds: Int = STUCK_TASK_SECONDS,
    private val stuckBuildSeconds: Int = STUCK_BUILD_SECONDS,
) {
    private val manifestFile = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val runs = instrumentedBuild.resolve("mutation/runs/$target")
    private val logDirectory = output.resolve(target)
    private val projectCache = output.resolve("cache")
    private val workers = List(workerCount) { index ->
        TestWorker(
            command = gradleCommand(projectCache(index)) + listOf(testTaskPath, "--rerun"),
            runs = runs.resolve("$index"),
            logs = if (index == 0) logDirectory else logDirectory.resolve("worker-$index"),
            output = output,
            stuckTaskSeconds = stuckTaskSeconds,
            stuckBuildSeconds = stuckBuildSeconds,
        )
    }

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
        fun runBaseline(excludedTests: List<Set<String>>, logs: String = "."): Pair<List<TestRun>, BaselineResult> {
            val limit = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS
            val runs = inParallel { _, worker ->
                worker.runTests(listOf(BASELINE_ID), limit, excludedTests, logs).getValue(BASELINE_ID)
            }
            val ids = sites.mapTo(mutableSetOf()) { it.id }
            val unchanged = sitesUnchanged()
            return runs to combineBaselines(runs.map { evaluateBaseline(it.execution, ids, unchanged) })
        }

        // Every worker runs the baseline at the same time, so tests that disturb each other fail before they decide a verdict
        val (allTestRuns, baseline) = runBaseline(ALL_TESTS)
        if (baseline !is BaselineResult.Passed) {
            val verdict = MutationVerdict.Error("baseline did not pass")
            return TargetResult.ManifestLoaded(baseline, sites.map { MutantResult(it, verdict) }, manifest.skippedSources)
        }
        val covered = sites.map { it.id }.filter { it in baseline.hits }
        val split = allTestRuns.first().let { splitTests(it.duration, it.classDurations, covered.size / workerCount) }
        val (splitRuns, splitBaseline) = if (split == ALL_TESTS) allTestRuns to baseline else runBaseline(split, "split")
        // Tests can depend on each other or ignore the filter
        val canSplit = splitBaseline is BaselineResult.Passed && splitBaseline.tests == baseline.tests
        val excludedTests = if (canSplit) split else ALL_TESTS
        val baselineRuns = if (canSplit) splitRuns else allTestRuns

        val timeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineRuns.maxOf { it.duration })
        val mutantRuns = inParallel { index, worker ->
            worker.runTests(covered.filterIndexed { position, _ -> position % workerCount == index }, timeout, excludedTests)
        }.flatMap { it.entries }.associate { it.toPair() }
        val unchanged = sitesUnchanged()
        val outcomes = sites.map { site ->
            val run = mutantRuns[site.id]
            val verdict = if (run == null) {
                MutationVerdict.NoCoverage
            } else {
                evaluateMutant(run.execution, baseline, site.id, unchanged, excludedTests.first())
            }
            MutantResult(site, verdict)
        }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(manifestFile))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    // Gradle locks the project cache during a build
    private fun projectCache(worker: Int): File = if (worker == 0) projectCache else output.resolve("cache-$worker")

    private fun prepare(log: File): String? = try {
        val exitCode = runGradle(gradleCommand(projectCache) + buildTaskPath, log)
        // The copies let the other workers reuse the compiled tests
        (1..<workerCount).map(::projectCache).forEach { copy ->
            copy.deleteRecursively()
            projectCache.copyRecursively(copy)
        }
        if (exitCode == 0) null else "Gradle exited with $exitCode"
    } catch (error: IOException) {
        error.reportMessage()
    }

    private fun <T> inParallel(block: (index: Int, worker: TestWorker) -> T): List<T> {
        val executor = Executors.newFixedThreadPool(workerCount)
        try {
            return executor.invokeAll(workers.mapIndexed { index, worker -> Callable { block(index, worker) } }).map { it.get() }
        } finally {
            executor.shutdownNow()
            // An interrupted worker still has to stop its build
            executor.awaitTermination(1, TimeUnit.MINUTES)
        }
    }
}
