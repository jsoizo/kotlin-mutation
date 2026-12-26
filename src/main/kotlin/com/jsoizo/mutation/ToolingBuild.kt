package com.jsoizo.mutation

import org.gradle.api.GradleException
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration

private const val CANCELLATION_GRACE_SECONDS = 10L

internal fun runToolingBuild(
    command: GradleCommand.Tooling,
    arguments: List<String>,
    log: File,
    hits: Path,
    deadline: GradleDeadline?,
): GradleRun = log.outputStream().use { output ->
    val connection = try {
        GradleConnector.newConnector().useInstallation(command.gradleHome).useGradleUserHomeDir(command.userHome)
            .forProjectDirectory(command.rootDir).connect()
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
            .setEnvironmentVariables(System.getenv() - mutationEnvironmentKeys)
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
        val exitCode = when (val failure = finished.get()) {
            null -> 0
            is BuildException -> 1
            else -> throw connectionFailure(failure, output)
        }
        completedBuild(exitCode, hits)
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
internal fun stopDaemon(hits: Path, log: File) {
    try {
        // The file is empty for a moment while the daemon writes it
        val pid = Files.readString(daemonPidFile(hits)).toLongOrNull() ?: return
        val daemon = ProcessHandle.of(pid).orElse(null) ?: return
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
