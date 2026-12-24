package com.jsoizo.mutation

import org.gradle.StartParameter
import java.io.File

internal const val WORKER_PROPERTY = "mutation.worker"
internal const val TARGET_PROPERTY = "mutation.target"
internal const val TEST_RUN_PROPERTY = "mutation.testRun"

internal class GradleInvocation(
    private val gradleHome: File,
    private val rootDir: File,
    workerPath: String,
    start: StartParameter,
    private val daemonEnabled: Boolean,
) {
    private val arguments = buildList {
        addAll(listOf("--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false"))
        start.projectProperties.filterKeys { !it.startsWith("mutation.") && it != "kotlin.incremental" }
            .forEach { (key, value) -> add("-P$key=$value") }
        start.systemPropertiesArgs.forEach { (key, value) -> add("-D$key=$value") }
        add("-Dorg.gradle.logging.level=${start.logLevel.name.lowercase()}")
        add("-P$WORKER_PROPERTY=$workerPath")
        if (start.isOffline) add("--offline")
    }

    fun commandFor(target: MutationTarget, projectCache: File, testRun: File): GradleCommand {
        val buildArguments = arguments + listOf(
            "--project-cache-dir", projectCache.absolutePath,
            "-P$TARGET_PROPERTY=${target.name}", "-P$TEST_RUN_PROPERTY=${testRun.absolutePath}",
        )
        // The Tooling API ignores org.gradle.daemon=false
        return if (target.runtime == MutationRuntime.JVM && daemonEnabled) {
            GradleCommand.Tooling(gradleHome, rootDir, buildArguments)
        } else {
            GradleCommand.Cli(
                listOf(gradleHome.resolve("bin/gradle").absolutePath, "-p", rootDir.absolutePath) + buildArguments,
            )
        }
    }
}

internal sealed interface GradleCommand {
    data class Cli(val command: List<String>) : GradleCommand
    data class Tooling(val gradleHome: File, val rootDir: File, val arguments: List<String>) : GradleCommand
}
