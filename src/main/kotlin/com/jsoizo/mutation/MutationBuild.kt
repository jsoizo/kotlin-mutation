package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

internal sealed interface Preparation {
    data class Ready(val manifest: MutationManifest) : Preparation
    data class Failed(val error: TargetResult.ManifestUnavailable) : Preparation
}

internal class MutationBuild(
    target: String,
    instrumentedBuild: File,
    private val output: File,
    private val gradleCommand: GradleCommand,
    private val buildTaskPath: String,
    private val testTaskPath: String,
) {
    private val files = MutationFiles(instrumentedBuild, target)
    private val logDirectory = output.resolve(target)

    fun prepare(): Preparation {
        Files.deleteIfExists(files.manifest.toPath())
        val log = logDirectory.resolve("build.log")
        fun failure(summary: String, cause: String) =
            Preparation.Failed(TargetResult.ManifestUnavailable(summary, cause, reportPath(log)))

        runPreparation(log)?.let { cause ->
            return failure("Could not load the mutation manifest because the preparation build failed.", cause)
        }
        return try {
            Preparation.Ready(readManifest())
        } catch (error: Exception) {
            val summary = when (error) {
                is NoSuchFileException -> "The mutation manifest file is missing."
                is IOException -> "The mutation manifest file could not be read."
                is IllegalArgumentException -> "The mutation manifest file is invalid."
                else -> throw error
            }
            failure(summary, error.reportMessage())
        }
    }

    fun sitesUnchanged(manifest: MutationManifest): Boolean = try {
        readManifest().mutations == manifest.mutations
    } catch (error: Exception) {
        if (error !is IOException && error !is IllegalArgumentException) throw error
        false
    }

    private fun readManifest(): MutationManifest = Json.decodeFromString(Files.readString(files.manifest.toPath()))

    // Reports are copied to other machines, for example as CI artifacts
    private fun reportPath(log: File): String = log.relativeTo(output).invariantSeparatorsPath

    private fun runPreparation(log: File): String? = try {
        when (val run = runGradle(gradleCommand, listOf(buildTaskPath), log, 0, null)) {
            is GradleRun.Completed -> if (run.exitCode == 0) null else "Gradle exited with ${run.exitCode}"
            is GradleRun.TimedOut -> timeoutReason(run.seconds)
        }
    } catch (error: IOException) {
        error.reportMessage()
    }

    fun runTests(activeId: Int, limit: TimeLimit, failFast: Boolean): TestExecution {
        val log = logDirectory.resolve("$activeId.log")
        val path = reportPath(log)
        val resultsDirectory = files.testResults.toPath()
        val testRunFailure = files.testRunFailure.toPath()
        // Passed even if false, because the child build also reads gradle.properties
        val arguments = listOf(testTaskPath, "--rerun", "-P$FAIL_FAST_PROPERTY=$failFast")
        return try {
            deleteTestResults(resultsDirectory)
            Files.deleteIfExists(testRunFailure)
            when (val run = runGradle(gradleCommand, arguments, log, activeId, limit)) {
                is GradleRun.TimedOut -> TestExecution.Timeout(path, run.hits, run.seconds)
                is GradleRun.Completed -> evaluateCompletedTestRun(
                    run.exitCode, readTestResults(resultsDirectory, failFast), Files.exists(testRunFailure), run.hits, path,
                )
            }
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestExecution.Error(path, error.reportMessage())
        }
    }
}
