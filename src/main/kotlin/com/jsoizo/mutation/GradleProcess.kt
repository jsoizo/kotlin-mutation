package com.jsoizo.mutation

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

internal const val ACTIVE_ID_PROPERTY = "mutation.activeId"
internal const val HITS_PROPERTY = "mutation.hits"
internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

internal val mutationEnvironmentKeys = setOf(ACTIVE_ID_ENV, HITS_ENV)

// The hits directory may contain only mutation IDs
internal fun daemonPidFile(hits: Path): Path = hits.resolveSibling("${hits.fileName}.pid")

internal sealed interface GradleRun {
    data class Completed(val exitCode: Int, val hits: Set<Int>) : GradleRun

    /** [hits] leaves out a mutant that was reached only while the run was being stopped. */
    data class TimedOut(val seconds: Int, val hits: Set<Int>) : GradleRun
}

@OptIn(ExperimentalPathApi::class)
internal fun runGradle(
    command: GradleCommand,
    tasks: List<String>,
    log: File,
    activeId: Int,
    limit: TimeLimit?,
): GradleRun {
    val logPath = log.toPath()
    val logDirectory = logPath.parent
    if (Files.isSymbolicLink(logDirectory) || Files.isSymbolicLink(logPath)) {
        throw IOException("Cannot write ${logDirectory.fileName}/${logPath.fileName} through a symbolic link")
    }
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val deadline = limit?.let { GradleDeadline(it, hits, activeId) }
        val arguments = tasks + listOf("-P$ACTIVE_ID_PROPERTY=$activeId", "-P$HITS_PROPERTY=${hits.toAbsolutePath()}")
        return when (command) {
            is GradleCommand.Cli -> {
                val builder = ProcessBuilder(command.command + arguments).redirectErrorStream(true).redirectOutput(log)
                builder.environment().keys.removeAll(mutationEnvironmentKeys)
                awaitExit(builder.start(), hits, deadline)
            }
            is GradleCommand.Tooling -> runToolingBuild(command, arguments, log, hits, deadline)
        }
    } finally {
        try {
            hits.deleteRecursively()
        } finally {
            Files.deleteIfExists(daemonPidFile(hits))
        }
    }
}

internal fun completedBuild(exitCode: Int, hits: Path): GradleRun.Completed {
    val ids = Files.newDirectoryStream(hits).use { paths -> paths.map { it.fileName.toString().toInt() }.toSet() }
    return GradleRun.Completed(exitCode, ids)
}

private fun awaitExit(process: Process, hits: Path, deadline: GradleDeadline?): GradleRun = try {
    val timedOut = deadline?.await { process.waitFor(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
    if (timedOut != null) terminate(process, hits)
    timedOut ?: completedBuild(process.waitFor(), hits)
} catch (interrupted: InterruptedException) {
    terminate(process, hits)
    throw interrupted
}

private fun terminate(process: Process, hits: Path) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
    stopTestProcesses(hits)
}
