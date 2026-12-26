package com.jsoizo.mutation

import org.gradle.StartParameter
import java.io.File

internal const val WORKER_PROPERTY = "mutation.worker"
internal const val TARGET_PROPERTY = "mutation.target"
internal const val FAIL_FAST_PROPERTY = "mutation.failFast"

internal class GradleInvocation(
    private val gradleHome: File,
    private val rootDir: File,
    output: File,
    private val workerPath: String,
    start: StartParameter,
    private val daemonEnabled: Boolean,
) {
    private val userHome = start.gradleUserHomeDir
    private val excludedTasks = start.excludedTaskNames
    private val arguments = buildList {
        addAll(listOf("--project-cache-dir", output.resolve("cache").absolutePath))
        addAll(listOf("--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false"))
        start.projectProperties.filterKeys { !it.startsWith("mutation.") && it != "kotlin.incremental" }
            .forEach { (key, value) -> add("-P$key=$value") }
        start.systemPropertiesArgs.forEach { (key, value) -> add("-D$key=$value") }
        add("-Dorg.gradle.logging.level=${start.logLevel.name.lowercase()}")
        add("-P$WORKER_PROPERTY=$workerPath")
        if (start.isOffline) add("--offline")
        start.initScripts.forEach { addAll(listOf("--init-script", it.absolutePath)) }
        start.includedBuilds.forEach { addAll(listOf("--include-build", it.absolutePath)) }
    }

    fun commandFor(target: MutationTarget): GradleCommand {
        // `build testMutant -x jvmTest` leaves out the normal test run, not mutation testing
        val testTask = setOf(target.testTask, "${workerPath.removeSuffix(":")}:${target.testTask}")
        val buildArguments = arguments + "-P$TARGET_PROPERTY=${target.name}" +
            (excludedTasks - testTask).flatMap { listOf("--exclude-task", it) }
        // The Tooling API ignores org.gradle.daemon=false
        return if (target.runtime == MutationRuntime.JVM && daemonEnabled) {
            GradleCommand.Tooling(gradleHome, userHome, rootDir, buildArguments)
        } else {
            GradleCommand.Cli(
                listOf(
                    gradleHome.resolve("bin/gradle").absolutePath, "-p", rootDir.absolutePath,
                    "--gradle-user-home", userHome.absolutePath,
                ) + buildArguments,
            )
        }
    }
}

internal sealed interface GradleCommand {
    data class Cli(val command: List<String>) : GradleCommand
    data class Tooling(val gradleHome: File, val userHome: File, val rootDir: File, val arguments: List<String>) : GradleCommand
}
