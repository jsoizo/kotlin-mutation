package com.jsoizo.mutation

import org.gradle.api.logging.Logging
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val ACTIVE_ID_PROPERTY = "mutation.activeId"
internal const val HITS_PROPERTY = "mutation.hits"
internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

internal data class GradleRun(val exitCode: Int?, val hits: Set<Int>)

internal fun runGradle(
    command: List<String>,
    log: File,
    activeId: Int,
    timeoutSeconds: Int?,
): GradleRun {
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val properties = listOf("-P$ACTIVE_ID_PROPERTY=$activeId", "-P$HITS_PROPERTY=${hits.toAbsolutePath()}")
        val builder = ProcessBuilder(command + properties).redirectErrorStream(true).redirectOutput(log)
        builder.environment().remove(ACTIVE_ID_ENV)
        builder.environment().remove(HITS_ENV)
        val exitCode = awaitExit(builder.start(), hits, timeoutSeconds)
        val reached = Files.newDirectoryStream(hits).use { paths ->
            paths.map { it.fileName.toString().toInt() }.toSet()
        }
        return GradleRun(exitCode, reached)
    } finally {
        hits.toFile().deleteRecursively()
    }
}

private fun awaitExit(process: Process, hits: Path, timeoutSeconds: Int?): Int? = try {
    when {
        timeoutSeconds == null -> process.waitFor()
        process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS) -> process.exitValue()
        else -> {
            terminate(process, hits)
            null
        }
    }
} catch (interrupted: InterruptedException) {
    terminate(process, hits)
    throw interrupted
}

private fun terminate(process: Process, hits: Path) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
    // A Gradle daemon that is about to expire exits without stopping its native test process
    try {
        testProcesses(hits).forEach { it.destroyForcibly() }
    } catch (error: IOException) {
        Logging.getLogger("com.jsoizo.mutation").warn("Could not check for test processes left by a stopped run. ${error.message}")
    }
}
