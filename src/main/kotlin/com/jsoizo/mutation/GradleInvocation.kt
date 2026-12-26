package com.jsoizo.mutation

import org.gradle.api.Project
import org.gradle.util.internal.NameMatcher
import java.io.File

internal const val WORKER_PROPERTY = "mutation.worker"
internal const val TARGET_PROPERTY = "mutation.target"
internal const val FAIL_FAST_PROPERTY = "mutation.failFast"

internal class GradleInvocation(
    private val gradleHome: File,
    project: Project,
    output: File,
    private val daemonEnabled: Boolean,
) {
    private val rootDir = project.rootDir
    private val workerPath = project.path
    private val start = project.gradle.startParameter
    private val userHome = start.gradleUserHomeDir
    private val invokingProject by lazy {
        project.rootProject.allprojects.firstOrNull { it.projectDir == start.currentDir } ?: project.rootProject
    }
    private val excludedTasks = start.excludedTaskNames.map { task ->
        when {
            ':' !in task -> task
            task.startsWith(':') -> project.rootProject.resolveTaskPath(task)
            else -> invokingProject.resolveTaskPath(task)
        }
    }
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

private fun Project.resolveTaskPath(path: String): String {
    val matcher = NameMatcher()
    val parts = path.removePrefix(":").split(':')
    var owner = this
    for (name in parts.dropLast(1)) {
        val children = owner.childProjects
        val candidates = if (owner == rootProject) children.keys + gradle.includedBuilds.map { it.name } else children.keys
        owner = children[matcher.find(name, candidates)] ?: return absoluteProjectPath(path)
    }
    val task = matcher.find(parts.last(), owner.tasks.names) ?: parts.last()
    return owner.absoluteProjectPath(task)
}

internal sealed interface GradleCommand {
    data class Cli(val command: List<String>) : GradleCommand
    data class Tooling(val gradleHome: File, val userHome: File, val rootDir: File, val arguments: List<String>) : GradleCommand
}
