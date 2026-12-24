package com.jsoizo.mutation

import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Returns the exit code, or null if the build was stopped because [isStuck] returned true. */
internal fun runGradle(command: List<String>, instrumentedBuild: File, log: File, isStuck: () -> Boolean = { false }): Int? {
    log.parentFile.mkdirs()
    val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log)
    builder.environment().remove(ACTIVE_ID_ENV)
    builder.environment().remove(HITS_ENV)
    val process = builder.start()
    try {
        while (!process.waitFor(1, TimeUnit.SECONDS)) {
            if (isStuck()) {
                terminate(process, instrumentedBuild)
                return null
            }
        }
        return process.exitValue()
    } catch (interrupted: InterruptedException) {
        terminate(process, instrumentedBuild)
        throw interrupted
    }
}

private fun terminate(process: Process, instrumentedBuild: File) {
    val descendants = process.descendants().use { it.toList() }
    process.destroyForcibly()
    descendants.asReversed().forEach { it.destroyForcibly() }
    // A Gradle daemon that is about to expire exits without stopping its native test process
    val roots = setOf(instrumentedBuild.absoluteFile.toPath(), instrumentedBuild.canonicalFile.toPath())
    ProcessHandle.allProcesses().use { processes ->
        processes.filter { candidate ->
            val executable = candidate.info().command().map(Path::of).orElse(null)
            executable != null && roots.any(executable::startsWith)
        }.forEach { it.destroyForcibly() }
    }
}
