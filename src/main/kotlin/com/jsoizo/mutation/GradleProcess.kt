package com.jsoizo.mutation

import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class GradleRun(val exitCode: Int?, val hits: Set<Int>)

internal fun runGradle(command: List<String>, log: File, activeId: Int, timeoutSeconds: Int?): GradleRun {
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log)
        builder.environment()["KOTLIN_MUTATION_ID"] = activeId.toString()
        builder.environment()["KOTLIN_MUTATION_HITS"] = hits.toAbsolutePath().toString()
        val exitCode = awaitExit(builder.start(), timeoutSeconds)
        val reached = Files.newDirectoryStream(hits).use { paths ->
            paths.map { it.fileName.toString().toInt() }.toSet()
        }
        return GradleRun(exitCode, reached)
    } finally {
        hits.toFile().deleteRecursively()
    }
}

private fun awaitExit(process: Process, timeoutSeconds: Int?): Int? = try {
    when {
        timeoutSeconds == null -> process.waitFor()
        process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS) -> process.exitValue()
        else -> {
            terminate(process)
            null
        }
    }
} catch (interrupted: InterruptedException) {
    terminate(process)
    throw interrupted
}

private fun terminate(process: Process) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
}
