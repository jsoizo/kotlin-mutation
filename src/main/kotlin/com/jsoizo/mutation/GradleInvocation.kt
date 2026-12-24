package com.jsoizo.mutation

import org.gradle.StartParameter
import java.io.File

internal const val WORKER_PROPERTY = "mutation.worker"
internal const val TARGET_PROPERTY = "mutation.target"
internal const val TESTS_PROPERTY = "mutation.tests"

internal class GradleInvocation(
    gradleHome: File,
    rootDir: File,
    workerPath: String,
    start: StartParameter,
) {
    private val command = buildList {
        addAll(listOf(gradleHome.resolve("bin/gradle").absolutePath, "-p", rootDir.absolutePath))
        addAll(listOf("--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false"))
        start.projectProperties.filterKeys { !it.startsWith("mutation.") && it != "kotlin.incremental" }
            .forEach { (key, value) -> add("-P$key=$value") }
        start.systemPropertiesArgs.forEach { (key, value) -> add("-D$key=$value") }
        add("-P$WORKER_PROPERTY=$workerPath")
        if (start.isOffline) add("--offline")
    }

    fun commandFor(target: String, projectCache: File): List<String> =
        command + listOf("--project-cache-dir", projectCache.absolutePath, "-P$TARGET_PROPERTY=$target")
}
