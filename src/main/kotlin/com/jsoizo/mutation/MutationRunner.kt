package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

private const val BASELINE_ID = 0
private const val BASELINE_TIMEOUT_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

/** Returns the test classes to run last, because most mutants already fail in the other ones. */
internal fun slowTestClasses(duration: Duration, classDurations: Map<String, Duration>, mutantsPerWorker: Int): Set<String> {
    val startup = duration - classDurations.values.sum()
    val slow = classDurations.filterValues { it > maxOf(startup, 1.seconds) }
    // The two parts need a baseline of their own
    val savesTime = slow.values.sum() * mutantsPerWorker > duration
    return if (slow.size < classDurations.size && savesTime) slow.keys else emptySet()
}

private fun Collection<Duration>.sum(): Duration = fold(Duration.ZERO, Duration::plus)

internal class MutationRunner(
    target: String,
    instrumentedBuild: File,
    private val output: File,
    gradleCommand: (projectCache: File, testRun: File) -> GradleCommand,
    private val buildTaskPath: String,
    testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
    workerCount: Int = 1,
) {
    private val manifestFile = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val logDirectory = output.resolve(target)

    // Gradle locks the project cache during a build
    private val projectCaches = List(workerCount) { output.resolve(if (it == 0) "cache" else "cache-$it") }
    private val workers = projectCaches.mapIndexed { index, cache ->
        val testRun = instrumentedBuild.resolve("mutation/test-runs/$target/$index")
        TestWorker(gradleCommand(cache, testRun), testTaskPath, TestRunFiles(testRun), logDirectory, output)
    }

    fun run(): TargetResult {
        Files.deleteIfExists(manifestFile)
        logDirectory.deleteRecursively()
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

        val ids = sites.mapTo(mutableSetOf()) { it.id }
        val workers = workers.take(maxOf(1, sites.size))
        fun runBaseline(parts: List<TestPart>, logName: String): Pair<List<List<TestRun>>, BaselineResult> {
            // The workers run at the same time, so tests that disturb each other fail before they decide a verdict
            val runs = inParallel(workers) { index, worker ->
                worker.run(BASELINE_ID, parts, if (index == 0) logName else "$logName-worker-$index")
            }
            val unchanged = sitesUnchanged()
            return runs to combineBaselines(runs.map { evaluateBaseline(combine(it), ids, unchanged) })
        }

        val baselineTimeout = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS
        val (allTestRuns, baseline) = runBaseline(listOf(TestPart(emptySet(), baselineTimeout)), "$BASELINE_ID")
        if (baseline !is BaselineResult.Passed) {
            val verdict = MutationVerdict.Error("baseline did not pass")
            return TargetResult.ManifestLoaded(baseline, sites.map { MutantResult(it, verdict) }, manifest.skippedSources)
        }
        val covered = sites.map { it.id }.filter { it in baseline.hits }
        // Only one worker can reuse the Gradle daemon of the preparation build
        val (_, duration, classDurations) = allTestRuns.map { it.single() }.minBy { it.duration }
        val slowTests = slowTestClasses(duration, classDurations, covered.size / workers.size)
        val slowTestsLast = listOf(slowTests, classDurations.keys - slowTests)
        val splitRuns = if (slowTests.isEmpty()) {
            null
        } else {
            val (runs, splitBaseline) = runBaseline(slowTestsLast.map { TestPart(it, baselineTimeout) }, "$BASELINE_ID-split")
            // Tests can depend on each other or ignore the filter
            runs.takeIf { splitBaseline is BaselineResult.Passed && splitBaseline.tests == baseline.tests }
        }
        val parts = (if (splitRuns == null) listOf(emptySet()) else slowTestsLast).mapIndexed { index, excluded ->
            val slowest = (splitRuns ?: allTestRuns).maxOf { it[index].duration }
            TestPart(excluded, fixedTimeoutSeconds ?: mutantTimeoutSeconds(slowest))
        }

        fun runMutant(worker: TestWorker, id: Int): List<TestRun> {
            val runs = worker.run(id, parts)
            val last = runs.last().execution
            if (last !is TestExecution.Timeout || id in last.hits) return runs
            // When memory is low, Gradle stops idle daemons, and starting a new one can use up the time limit
            return worker.run(id, parts.map { it.copy(timeoutSeconds = maxOf(it.timeoutSeconds, baselineTimeout)) })
        }

        val queue = ConcurrentLinkedQueue(covered)
        val verdicts = inParallel(workers) { _, worker ->
            generateSequence { queue.poll() }.associateWith { id ->
                evaluateMutant(combine(runMutant(worker, id)), baseline, id, sitesUnchanged(), parts.first().excludedTests)
            }
        }.fold(emptyMap<Int, MutationVerdict>()) { all, part -> all + part }
        val outcomes = sites.map { MutantResult(it, verdicts[it.id] ?: MutationVerdict.NoCoverage) }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(manifestFile))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): String? = try {
        val exitCode = runGradle(workers.first().command, listOf(buildTaskPath), log, BASELINE_ID, null).exitCode
        // The copies let the other workers reuse the compiled tests
        projectCaches.drop(1).forEach { copy ->
            copy.deleteRecursively()
            projectCaches.first().copyRecursively(copy)
        }
        if (exitCode == 0) null else "Gradle exited with $exitCode"
    } catch (error: IOException) {
        error.reportMessage()
    }

    private fun <T> inParallel(workers: List<TestWorker>, block: (index: Int, worker: TestWorker) -> T): List<T> {
        val executor = Executors.newFixedThreadPool(workers.size)
        try {
            val completion = ExecutorCompletionService<T>(executor)
            val results = workers.mapIndexed { index, worker -> completion.submit(Callable { block(index, worker) }) }
            // The first error stops the other workers
            repeat(workers.size) { completion.take().get() }
            return results.map { it.get() }
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            executor.shutdownNow()
            // An interrupted worker still has to stop its build
            executor.awaitTermination(1, TimeUnit.MINUTES)
        }
    }
}

private fun combine(runs: List<TestRun>): TestExecution = combineParts(runs.map { it.execution })
