package com.jsoizo.mutation.compiler

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import kotlin.concurrent.thread
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler

internal const val UNCAUGHT = "main threw "
private const val TIME_LIMIT_MILLIS = 5_000L
private const val MAX_OUTPUT_BYTES = 1_000_000

/**
 * Compiles [sources] together, each in its own package, without the plugin.
 * The result is null for each source with a compile error, except for the first one, which must compile.
 */
internal fun compileVariants(directory: File, sources: List<String>): List<MainFunction?> {
    val files = sources.mapIndexed { index, source ->
        directory.resolve("V$index.kt").apply { writeText("package v$index; $source") }
    }
    val classes = directory.resolve("classes")

    tailrec fun compiledIndices(candidates: Set<Int>): Set<Int> {
        val log = ByteArrayOutputStream()
        val exitCode = K2JVMCompiler().exec(
            PrintStream(log),
            "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", testedStdlib, "-d", classes.path,
            *candidates.map { files[it].path }.toTypedArray(),
        )
        if (exitCode == ExitCode.OK) return candidates
        val failed = Regex("""\bV(\d+)\.kt:\d+:\d+: error: """).findAll(log.toString()).map { it.groupValues[1].toInt() }.toSet()
        check(failed.isNotEmpty() && 0 !in failed) { log.toString() }
        return compiledIndices(candidates - failed)
    }

    val compiled = compiledIndices(files.indices.toSet())
    return files.indices.map { index -> if (index in compiled) MainFunction(classes, "v$index.V${index}Kt") else null }
}

internal class MainFunction(private val classes: File, private val className: String) {
    /** Runs in this process because a process for each mutant takes too long. */
    fun run(description: String, mutationId: Int? = null): ProgramRun {
        val hits = Files.createTempDirectory(classes.toPath().parent, "hits").toFile()
        val properties = mutationId?.let {
            mapOf("KOTLIN_MUTATION_ID" to "$it", "KOTLIN_MUTATION_HITS" to "$hits")
        }.orEmpty()
        val classpath = arrayOf(classes, File(testedStdlib)).map { it.toURI().toURL() }.toTypedArray()
        val systemOut = System.out
        val output = LimitedOutput()
        return URLClassLoader(classpath, ClassLoader.getPlatformClassLoader()).use { loader ->
            val main = loader.loadClass(className).getMethod("main")
            try {
                System.setOut(PrintStream(output, true))
                properties.forEach(System::setProperty)
                val runner = thread(isDaemon = true) {
                    try {
                        main.invoke(null)
                    } catch (e: Throwable) {
                        if (!output.stopped) println(UNCAUGHT + (e.cause ?: e).javaClass.simpleName)
                    }
                }
                runner.join(TIME_LIMIT_MILLIS)
                if (runner.isAlive) output.stopped = true
                check(!output.stopped) {
                    "$description does not finish within $TIME_LIMIT_MILLIS ms and $MAX_OUTPUT_BYTES bytes of output"
                }
                ProgramRun(output.toString().lines(), hits.list().orEmpty().map(String::toInt).toSet())
            } finally {
                properties.keys.forEach(System::clearProperty)
                System.setOut(systemOut)
            }
        }
    }
}

/** Throws at the next print after a limit is reached, which ends most endless programs. */
private class LimitedOutput : ByteArrayOutputStream() {
    @Volatile
    var stopped = false

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (size() > MAX_OUTPUT_BYTES) stopped = true
        check(!stopped)
        super.write(bytes, offset, length)
    }
}
