package com.jsoizo.mutation

import java.io.File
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
    instrumentedBuild: File,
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
        val exitCode = awaitExit(builder.start(), instrumentedBuild, timeoutSeconds)
        val reached = Files.newDirectoryStream(hits).use { paths ->
            paths.map { it.fileName.toString().toInt() }.toSet()
        }
        return GradleRun(exitCode, reached)
    } finally {
        hits.toFile().deleteRecursively()
    }
}

private fun awaitExit(process: Process, instrumentedBuild: File, timeoutSeconds: Int?): Int? = try {
    when {
        timeoutSeconds == null -> process.waitFor()
        process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS) -> process.exitValue()
        else -> {
            terminate(process, instrumentedBuild)
            null
        }
    }
} catch (interrupted: InterruptedException) {
    terminate(process, instrumentedBuild)
    throw interrupted
}

private fun terminate(process: Process, instrumentedBuild: File) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
    // A Gradle daemon that is about to expire exits without stopping its native test process
    val roots = setOf(instrumentedBuild.absoluteFile.toPath(), instrumentedBuild.canonicalFile.toPath())
    ProcessHandle.allProcesses().use { processes ->
        processes.filter { candidate ->
            val executable = candidate.info().command().map(Path::of).orElse(null)
            executable != null && roots.any(executable::startsWith)
        }.forEach { it.destroyForcibly() }
    }
}
