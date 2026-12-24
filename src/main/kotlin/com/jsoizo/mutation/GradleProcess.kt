package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.logging.Logging
import org.gradle.tooling.BuildCancelledException
import org.gradle.tooling.BuildException
import org.gradle.tooling.GradleConnectionException
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.ResultHandler
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal const val ACTIVE_ID_PROPERTY = "mutation.activeId"
internal const val HITS_PROPERTY = "mutation.hits"
internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

private const val CANCELLATION_GRACE_SECONDS = 10L
private val mutationEnvironment = setOf(ACTIVE_ID_ENV, HITS_ENV)

// The hits directory may contain only mutation IDs
internal fun daemonPidFile(hits: Path): Path = hits.resolveSibling("${hits.fileName}.pid")

internal data class GradleRun(val exitCode: Int?, val hits: Set<Int>)

internal fun runGradle(
    command: GradleCommand,
    tasks: List<String>,
    log: File,
    activeId: Int,
    timeoutSeconds: Int?,
): GradleRun {
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val arguments = tasks + listOf("-P$ACTIVE_ID_PROPERTY=$activeId", "-P$HITS_PROPERTY=${hits.toAbsolutePath()}")
        val exitCode = when (command) {
            is GradleCommand.Cli -> {
                val builder = ProcessBuilder(command.command + arguments).redirectErrorStream(true).redirectOutput(log)
                builder.environment().keys.removeAll(mutationEnvironment)
                awaitExit(builder.start(), hits, timeoutSeconds)
            }
            is GradleCommand.Tooling -> runToolingBuild(command, arguments, log, hits, timeoutSeconds)
        }
        val reached = Files.newDirectoryStream(hits).use { paths ->
            paths.map { it.fileName.toString().toInt() }.toSet()
        }
        return GradleRun(exitCode, reached)
    } finally {
        hits.toFile().deleteRecursively()
        Files.deleteIfExists(daemonPidFile(hits))
    }
}

private fun runToolingBuild(
    command: GradleCommand.Tooling,
    arguments: List<String>,
    log: File,
    hits: Path,
    timeoutSeconds: Int?,
): Int? = log.outputStream().use { output ->
    val connection = try {
        GradleConnector.newConnector().useInstallation(command.gradleHome).forProjectDirectory(command.rootDir).connect()
    } catch (error: GradleConnectionException) {
        throw connectionFailure(error, output)
    }
    val cancellation = GradleConnector.newCancellationTokenSource()
    val finished = CompletableFuture<GradleConnectionException?>()

    fun cancelBuild() {
        try {
            cancellation.cancel()
            val stopped = try {
                val failure = finished.get(CANCELLATION_GRACE_SECONDS, TimeUnit.SECONDS)
                failure == null || failure is BuildCancelledException || failure is BuildException
            } catch (_: TimeoutException) {
                false
            }
            if (!stopped) stopDaemon(hits, log)
        } finally {
            stopTestProcesses(hits)
        }
    }

    var started = false
    try {
        connection.newBuild().withArguments(command.arguments + arguments)
            .setEnvironmentVariables(System.getenv() - mutationEnvironment)
            .setStandardOutput(output).setStandardError(output)
            .withCancellationToken(cancellation.token())
            .run(object : ResultHandler<Void> {
                override fun onComplete(result: Void?) {
                    finished.complete(null)
                }

                override fun onFailure(failure: GradleConnectionException) {
                    finished.complete(failure)
                }
            })
        started = true

        val failure = try {
            if (timeoutSeconds == null) finished.get() else finished.get(timeoutSeconds.toLong(), TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            cancelBuild()
            return null
        } catch (interrupted: InterruptedException) {
            try {
                cancelBuild()
            } catch (error: Exception) {
                interrupted.addSuppressed(error)
            }
            throw interrupted
        }
        when (failure) {
            null -> 0
            is BuildException -> 1
            else -> throw connectionFailure(failure, output)
        }
    } finally {
        if (started && !finished.isDone) {
            // Closing a Tooling API connection waits for pending operations.
            finished.whenCompleteAsync { _, _ -> connection.close() }
        } else {
            connection.close()
        }
    }
}

// Reports are shared, so they must not contain the local paths in these messages
private fun connectionFailure(error: GradleConnectionException, log: OutputStream): IOException {
    PrintStream(log, true).let(error::printStackTrace)
    return IOException("Gradle could not complete the build", error)
}

// After a test prints without end, a cancelled daemon can take minutes to process the output.
// Its late writes could change the results of the next mutant.
private fun stopDaemon(hits: Path, log: File) {
    try {
        val daemon = ProcessHandle.of(Files.readString(daemonPidFile(hits)).toLong()).orElse(null) ?: return
        daemon.destroyForcibly()
        daemon.onExit().get(CANCELLATION_GRACE_SECONDS, TimeUnit.SECONDS)
    } catch (error: Exception) {
        if (error !is IOException && error !is TimeoutException) throw error
        throw GradleException("Could not stop the cancelled Gradle build. See $log", error)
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
    stopTestProcesses(hits)
}

private fun stopTestProcesses(hits: Path) {
    // A Gradle daemon can exit while its test process is still running.
    try {
        testProcesses(hits).forEach { it.destroyForcibly() }
    } catch (error: IOException) {
        Logging.getLogger("com.jsoizo.mutation").warn("Could not check for test processes left by a stopped run. ${error.message}")
    }
}

private fun testProcesses(hits: Path): List<ProcessHandle> {
    val setting = "$HITS_ENV=${hits.toAbsolutePath()}"
    // The environment may have been replaced, but a JVM system property stays in the arguments
    val tokens = setOf(setting, "-D$setting")
    return if (System.getProperty("os.name") == "Linux") {
        ProcessHandle.allProcesses().use { it.toList() }.filter { process ->
            listOf("environ", "cmdline").any { file -> linuxProcessEntries(process.pid(), file).any(tokens::contains) }
        }
    } else {
        processesListedWith(tokens)
    }
}

private fun linuxProcessEntries(pid: Long, file: String): List<String> = try {
    // Files.readAllBytes would fail for every process if the thread is interrupted
    File("/proc/$pid/$file").readBytes().decodeToString().split('\u0000')
} catch (_: IOException) {
    // The process has exited or belongs to another user
    emptyList()
}

private fun processesListedWith(tokens: Set<String>): List<ProcessHandle> {
    val builder = ProcessBuilder("ps", "axeww", "-o", "pid=,command=").redirectError(ProcessBuilder.Redirect.DISCARD)
    // ps escapes non-ASCII paths in the C locale
    builder.environment()["LC_ALL"] = "en_US.UTF-8"
    val ps = builder.start()
    val lines = ps.inputStream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
    // Unlike waitFor, join lets the cleanup finish when the thread is interrupted
    val exitCode = ps.onExit().join().exitValue()
    if (exitCode != 0) throw IOException("ps exited with $exitCode")
    return lines.filter { line -> tokens.any { " $it " in "$line " } }
        .mapNotNull { line -> ProcessHandle.of(line.trim().substringBefore(' ').toLong()).orElse(null) }
}
