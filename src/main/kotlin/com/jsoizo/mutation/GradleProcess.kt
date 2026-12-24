package com.jsoizo.mutation

import org.gradle.api.logging.Logging
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val ACTIVE_ID_PROPERTY = "mutation.activeId"
internal const val HITS_PROPERTY = "mutation.hits"
internal const val ACTIVE_ID_ENV = "KOTLIN_MUTATION_ID"
internal const val HITS_ENV = "KOTLIN_MUTATION_HITS"

internal data class GradleRun(val exitCode: Int?, val hits: Set<Int>)

internal fun runGradle(
    command: List<String>,
    log: File,
    activeId: Int,
    timeoutSeconds: Int?,
): GradleRun {
    val hits = log.resolveSibling("hits-${UUID.randomUUID()}").toPath()
    try {
        Files.createDirectories(hits)
        val properties = listOf("-P$ACTIVE_ID_PROPERTY=$activeId", "-P$HITS_PROPERTY=${hits.toAbsolutePath()}")
        val builder = ProcessBuilder(command + properties).redirectErrorStream(true).redirectOutput(log)
        builder.environment().remove(ACTIVE_ID_ENV)
        builder.environment().remove(HITS_ENV)
        val exitCode = awaitExit(builder.start(), hits, timeoutSeconds)
        val reached = Files.newDirectoryStream(hits).use { paths ->
            paths.map { it.fileName.toString().toInt() }.toSet()
        }
        return GradleRun(exitCode, reached)
    } finally {
        hits.toFile().deleteRecursively()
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
    // A Gradle daemon that is about to expire exits without stopping its native test process
    try {
        testProcesses(hits).forEach { it.destroyForcibly() }
    } catch (error: IOException) {
        Logging.getLogger("com.jsoizo.mutation").warn("Could not check for test processes left by a stopped run. ${error.message}")
    }
}

internal fun testProcesses(hits: Path): List<ProcessHandle> {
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
