package com.jsoizo.mutation

import org.gradle.api.logging.Logging
import java.io.File
import java.io.IOException
import java.nio.file.Path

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
