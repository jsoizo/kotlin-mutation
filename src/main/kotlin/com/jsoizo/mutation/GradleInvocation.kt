package com.jsoizo.mutation

import org.gradle.StartParameter
import java.io.File

internal const val WORKER_PROPERTY = "mutation.worker"
internal const val TARGET_PROPERTY = "mutation.target"

internal class GradleInvocation(
    gradleHome: File,
    rootDir: File,
    output: File,
    workerPath: String,
    start: StartParameter,
) {
    private val command = buildList {
        addAll(listOf(gradleHome.resolve("bin/gradle").absolutePath, "-p", rootDir.absolutePath))
        addAll(listOf("--project-cache-dir", output.resolve("cache").absolutePath))
        addAll(listOf("--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false"))
        start.projectProperties.filterKeys { !it.startsWith("mutation.") && it != "kotlin.incremental" }
            .forEach { (key, value) -> add("-P$key=$value") }
        start.systemPropertiesArgs.forEach { (key, value) -> add("-D$key=$value") }
        add("-P$WORKER_PROPERTY=$workerPath")
        if (start.isOffline) add("--offline")
    }

    fun commandFor(target: String): List<String> = command + "-P$TARGET_PROPERTY=$target"
}
