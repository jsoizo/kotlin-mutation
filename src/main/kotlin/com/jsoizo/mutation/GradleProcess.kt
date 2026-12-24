package com.jsoizo.mutation

import org.gradle.api.logging.Logging
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Returns the exit code, or null if the build was stopped because [isStuck] returned true.
 * Stopping the build also stops the tests of [runs] that it started.
 */
internal fun runGradle(command: List<String>, log: File, runs: File? = null, isStuck: () -> Boolean = { false }): Int? {
    log.parentFile.mkdirs()
    val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log)
    builder.environment().remove(ACTIVE_ID_ENV)
    builder.environment().remove(HITS_ENV)
    val process = builder.start()
    try {
        while (!process.waitFor(1, TimeUnit.SECONDS)) {
            if (isStuck()) {
                terminate(process, runs)
                return null
            }
        }
        return process.exitValue()
    } catch (interrupted: InterruptedException) {
        terminate(process, runs)
        throw interrupted
    }
}

private fun terminate(process: Process, runs: File?) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
    // A Gradle daemon that is about to expire exits without stopping its native test process
    try {
        if (runs != null) testProcesses(runs).forEach { it.destroyForcibly() }
    } catch (error: IOException) {
        Logging.getLogger("com.jsoizo.mutation").warn("Could not check for test processes left by a stopped run. ${error.message}")
    }
}

private fun testProcesses(runs: File): List<ProcessHandle> {
    val setting = "$HITS_ENV=${runs.absolutePath}${File.separator}"
    // The environment may have been replaced, but a JVM system property stays in the arguments
    val prefixes = setOf(setting, "-D$setting")
    return if (System.getProperty("os.name") == "Linux") {
        ProcessHandle.allProcesses().use { it.toList() }.filter { process ->
            listOf("environ", "cmdline").any { file -> linuxProcessEntries(process.pid(), file).any { entry -> prefixes.any(entry::startsWith) } }
        }
    } else {
        processesListedWith(prefixes)
    }
}

private fun linuxProcessEntries(pid: Long, file: String): List<String> = try {
    // Files.readAllBytes would fail for every process if the thread is interrupted
    File("/proc/$pid/$file").readBytes().decodeToString().split('\u0000')
} catch (_: IOException) {
    // The process has exited or belongs to another user
    emptyList()
}

private fun processesListedWith(prefixes: Set<String>): List<ProcessHandle> {
    val builder = ProcessBuilder("ps", "axeww", "-o", "pid=,command=").redirectError(ProcessBuilder.Redirect.DISCARD)
    // ps escapes non-ASCII paths in the C locale
    builder.environment()["LC_ALL"] = "en_US.UTF-8"
    val ps = builder.start()
    val lines = ps.inputStream.bufferedReader(Charsets.UTF_8).use { it.readLines() }
    // Unlike waitFor, join lets the cleanup finish when the thread is interrupted
    val exitCode = ps.onExit().join().exitValue()
    if (exitCode != 0) throw IOException("ps exited with $exitCode")
    return lines.filter { line -> prefixes.any { " $it" in line } }
        .mapNotNull { line -> ProcessHandle.of(line.trim().substringBefore(' ').toLong()).orElse(null) }
}
