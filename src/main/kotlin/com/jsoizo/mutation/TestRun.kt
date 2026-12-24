package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

internal const val BASELINE_ID = 0

/**
 * Asks a worker build to run the tests once per mutant. [excludedTests] has one element for each part of the tests,
 * and a failed part skips the parts after it.
 */
@Serializable
internal data class TestRequest(
    val ids: List<Int>,
    val limitSeconds: Int,
    val excludedTests: List<Set<String>>,
    val logs: String,
)

internal enum class TestTaskResult { PASSED, FAILED, TIMED_OUT }

@Serializable
internal data class TestRunOutcome(val result: TestTaskResult, val testRunFailed: Boolean, val millis: Long)

/** The files that the runner and one worker build use to talk to each other. */
internal class TestBuildFiles(val directory: File) {
    private val request = directory.resolve("request.json")

    fun writeRequest(value: TestRequest) {
        directory.deleteRecursively()
        Files.createDirectories(directory.toPath())
        request.writeText(Json.encodeToString(value))
    }

    fun readRequest(): TestRequest = Json.decodeFromString(request.readText())

    fun run(id: Int) = TestRunFiles(directory.resolve("$id"))
}

/** The files that a worker build writes when it runs the tests with one mutant. */
internal class TestRunFiles(private val directory: File) {
    private val started = directory.resolve("started")
    private val outcome = directory.resolve("outcome.json")
    val hits = directory.resolve("hits")
    val results = directory.resolve("results")

    fun start() {
        Files.createDirectories(hits.toPath())
        started.createNewFile()
    }

    fun finish(result: TestRunOutcome) {
        val written = directory.resolve("outcome.json.tmp")
        written.writeText(Json.encodeToString(result))
        Files.move(written.toPath(), outcome.toPath(), ATOMIC_MOVE)
    }

    /** The time when the run started, or null if it did not start. */
    fun startedMillis(): Long? = started.takeIf { it.exists() }?.lastModified()

    fun finishedMillis(): Long? = outcome.takeIf { it.exists() }?.lastModified()

    fun outcome(): TestRunOutcome? = outcome.takeIf { it.exists() }?.let { Json.decodeFromString(it.readText()) }

    fun reachedMutants(): Set<Int> = hits.list().orEmpty().map { it.toInt() }.toSet()
}
