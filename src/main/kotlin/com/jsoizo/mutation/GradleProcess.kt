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
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val ACTIVE_ID_PROPERTY = "mutation.activeId"
internal const val HITS_PROPERTY = "mutation.hits"
internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

private const val CANCELLATION_GRACE_SECONDS = 10L
private val mutationEnvironment = setOf(ACTIVE_ID_ENV, HITS_ENV)

// The hits directory may contain only mutation IDs
internal fun daemonPidFile(hits: Path): Path = hits.resolveSibling("${hits.fileName}.pid")

internal sealed interface GradleRun {
    data class Completed(val exitCode: Int, val hits: Set<Int>) : GradleRun

    /** [hits] leaves out a mutant that was reached only while the run was being stopped. */
    data class TimedOut(val seconds: Int, val hits: Set<Int>) : GradleRun
}

/** Only a mutant that was reached can cause an endless run, and starting Gradle can take much longer than usual. */
internal data class TimeLimit(val secondsToReachMutant: Int, val secondsAfterwards: Int)

@OptIn(ExperimentalPathApi::class)
internal fun runGradle(
    command: GradleCommand,
    tasks: List<String>,
    log: File,
    activeId: Int,
    limit: TimeLimit?,
): GradleRun {
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val deadline = limit?.let { Deadline(it, hits, activeId) }
        val arguments = tasks + listOf("-P$ACTIVE_ID_PROPERTY=$activeId", "-P$HITS_PROPERTY=${hits.toAbsolutePath()}")
        return when (command) {
            is GradleCommand.Cli -> {
                val builder = ProcessBuilder(command.command + arguments).redirectErrorStream(true).redirectOutput(log)
                builder.environment().keys.removeAll(mutationEnvironment)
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

private fun recordedHits(hits: Path): Set<Int> =
    Files.newDirectoryStream(hits).use { paths -> paths.map { it.fileName.toString().toInt() }.toSet() }

private class Deadline(private val limit: TimeLimit, private val hits: Path, private val activeId: Int) {
    /** Calls [isFinished], which waits for the given time, until it returns `true` or the time is over. */
    fun await(isFinished: (Duration) -> Boolean): GradleRun.TimedOut? {
        val hit = hits.resolve("$activeId")
        val start = TimeSource.Monotonic.markNow()
        var reached: TimeSource.Monotonic.ValueTimeMark? = null
        while (!isFinished(100.milliseconds)) {
            if (reached == null && Files.exists(hit)) reached = TimeSource.Monotonic.markNow()
            val seconds = if (reached == null) limit.secondsToReachMutant else limit.secondsAfterwards
            if ((reached ?: start).elapsedNow() > seconds.seconds) {
                return GradleRun.TimedOut(seconds, if (reached == null) emptySet() else setOf(activeId))
            }
        }
        return null
    }
}

private fun runToolingBuild(
    command: GradleCommand.Tooling,
    arguments: List<String>,
    log: File,
    hits: Path,
    deadline: Deadline?,
): GradleRun = log.outputStream().use { output ->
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

        val timedOut = try {
            if (deadline == null) finished.get()
            deadline?.await { finished.isDoneWithin(it) }
        } catch (interrupted: InterruptedException) {
            try {
                cancelBuild()
            } catch (error: Exception) {
                interrupted.addSuppressed(error)
            }
            throw interrupted
        }
        if (timedOut != null) {
            cancelBuild()
            return timedOut
        }
        when (val failure = finished.get()) {
            null -> GradleRun.Completed(0, recordedHits(hits))
            is BuildException -> GradleRun.Completed(1, recordedHits(hits))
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

private fun CompletableFuture<*>.isDoneWithin(duration: Duration): Boolean = try {
    get(duration.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    true
} catch (_: TimeoutException) {
    false
}

private fun awaitExit(process: Process, hits: Path, deadline: Deadline?): GradleRun = try {
    val timedOut = deadline?.await { process.waitFor(it.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
    if (timedOut != null) terminate(process, hits)
    timedOut ?: GradleRun.Completed(process.waitFor(), recordedHits(hits))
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

internal fun stopTestProcesses(hits: Path) {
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
