package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val BASELINE_ID = 0
private const val BASELINE_TIMEOUT_SECONDS = 180
private val RUN_LOG_NAME = Regex("""(?:build|\d+|$BASELINE_ID-worker-\d+)\.log""")

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner(
    target: String,
    instrumentedBuild: File,
    private val output: File,
    gradleCommand: (projectCache: File, testRun: File) -> GradleCommand,
    private val buildTaskPath: String,
    testTaskPath: String,
    private val fixedTimeoutSeconds: Int?,
    workerCount: Int,
) {
    private val manifestFile = instrumentedBuild.resolve("mutation/$target.json").toPath()
    private val logDirectory = output.resolve(target)

    private val workers = List(workerCount) { index ->
        // Gradle locks the project cache during a build
        val projectCache = output.resolve(if (index == 0) "cache" else "cache-$index")
        val testRun = instrumentedBuild.resolve("mutation/test-runs/$target/$index")
        TestWorker(gradleCommand(projectCache, testRun), testTaskPath, TestRunFiles(testRun), logDirectory, output)
    }

    fun run(): TargetResult {
        Files.deleteIfExists(manifestFile)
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
        val neededWorkers = workers.take(maxOf(1, sites.size))
        val baselineTimeout = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS
        // The workers run at the same time, so tests that disturb each other fail before they decide a verdict
        val baselineRuns = inParallel(neededWorkers) { index, worker ->
            val logName = if (index == 0) "$BASELINE_ID" else "$BASELINE_ID-worker-$index"
            worker.run(BASELINE_ID, TimeLimit(baselineTimeout, baselineTimeout), logName)
        }
        val unchanged = sitesUnchanged()
        val baseline = combineBaselines(baselineRuns.map { evaluateBaseline(it.value, ids, unchanged) })
        if (baseline !is BaselineResult.Passed) {
            val verdict = MutationVerdict.Error("baseline did not pass")
            return TargetResult.ManifestLoaded(baseline, sites.map { MutantResult(it, verdict) }, manifest.skippedSources)
        }
        val timeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineRuns.maxOf { it.duration })
        val limit = TimeLimit(maxOf(baselineTimeout, timeout), timeout)

        val queue = ConcurrentLinkedQueue(ids.filter { it in baseline.hits })
        val verdicts = inParallel(neededWorkers) { _, worker ->
            generateSequence { queue.poll() }.associateWith { id ->
                evaluateMutant(worker.run(id, limit).value, baseline, id, sitesUnchanged())
            }
        }.fold(emptyMap<Int, MutationVerdict>()) { all, part -> all + part }
        val outcomes = sites.map { MutantResult(it, verdicts[it.id] ?: MutationVerdict.NoCoverage) }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(manifestFile))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun prepare(log: File): String? = try {
        clearRunLogs()
        when (val run = runGradle(workers.first().command, listOf(buildTaskPath), log, BASELINE_ID, null)) {
            is GradleRun.Completed -> if (run.exitCode == 0) null else "Gradle exited with ${run.exitCode}"
            is GradleRun.TimedOut -> timeoutReason(run.seconds)
        }
    } catch (error: IOException) {
        error.reportMessage()
    }

    private fun clearRunLogs() {
        val directory = Files.createDirectories(logDirectory.toPath())
        if (Files.isSymbolicLink(directory)) throw IOException("Refusing to clear logs through a symbolic link: $directory")
        Files.newDirectoryStream(directory) { RUN_LOG_NAME.matches(it.fileName.toString()) }.use { logs ->
            for (log in logs) {
                if (!Files.isDirectory(log, NOFOLLOW_LINKS)) Files.deleteIfExists(log)
            }
        }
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
