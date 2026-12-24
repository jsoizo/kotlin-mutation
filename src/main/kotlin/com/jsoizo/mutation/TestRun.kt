package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal const val BASELINE_ID = 0

internal enum class TestTaskResult { PASSED, FAILED, TIMED_OUT }

@Serializable
internal data class TestRunOutcome(val result: TestTaskResult, val testRunFailed: Boolean, val millis: Long)

/** The files that a worker build writes when it runs the tests with the mutant [id]. */
internal class TestRunFiles(runs: File, id: Int) {
    private val directory = runs.resolve("$id")
    private val outcome = directory.resolve("outcome.json")
    val hits = directory.resolve("hits")
    val results = directory.resolve("results")

    fun start() {
        Files.createDirectories(hits.toPath())
    }

    fun finish(result: TestRunOutcome) {
        val written = directory.resolve("outcome.json.tmp")
        written.writeText(Json.encodeToString(result))
        Files.move(written.toPath(), outcome.toPath(), ATOMIC_MOVE)
    }

    /** The time when the run started, or null if it did not start. */
    fun startedMillis(): Long? = hits.takeIf { it.exists() }?.let { directory.lastModified() }

    fun finishedMillis(): Long? = outcome.takeIf { it.exists() }?.lastModified()

    fun outcome(): TestRunOutcome? = outcome.takeIf { it.exists() }?.let { Json.decodeFromString(it.readText()) }

    fun reachedMutants(): Set<Int> = hits.list().orEmpty().map { it.toInt() }.toSet()
}
