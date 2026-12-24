package com.jsoizo.mutation.compiler

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.reflect.KClass
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler

internal const val UNCAUGHT = "main threw "
private const val ID_PROPERTY = "KOTLIN_MUTATION_ID"
private const val HITS_PROPERTY = "KOTLIN_MUTATION_HITS"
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

internal class MainFunction(val classes: File, val className: String)

/** Runs programs in one other process, because a process for each mutant takes too long. */
internal class ProgramRunner : AutoCloseable {
    private val process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").path,
        "-classpath", listOf(ProgramWorker::class, Unit::class).joinToString(File.pathSeparator) { it.location },
        ProgramWorker::class.java.name,
    ).redirectError(ProcessBuilder.Redirect.INHERIT).apply {
        environment() -= listOf(ID_PROPERTY, HITS_PROPERTY)
    }.start()
    private val requests = DataOutputStream(process.outputStream)
    private val responses = DataInputStream(process.inputStream)

    fun run(program: MainFunction, description: String, mutationId: Int? = null): ProgramRun {
        val hits = Files.createTempDirectory(program.classes.toPath().parent, "hits").toFile()
        val output = try {
            listOf(program.classes.path, testedStdlib, program.className, mutationId?.toString().orEmpty(), hits.path)
                .forEach(requests::writeUTF)
            requests.flush()
            responses.readNBytes(responses.readInt()).decodeToString()
        } catch (e: IOException) {
            throw IllegalStateException(
                "$description does not finish within $TIME_LIMIT_MILLIS ms and $MAX_OUTPUT_BYTES bytes of output, or exits",
                e,
            )
        }
        return ProgramRun(output.lines(), hits.list().orEmpty().map(String::toInt).toSet())
    }

    override fun close() {
        process.destroyForcibly()
    }
}

private val KClass<*>.location get() = File(java.protectionDomain.codeSource.location.toURI()).path

/** The process of [ProgramRunner]. It ends itself when a program reaches a limit, because a thread cannot be stopped. */
internal object ProgramWorker {
    @JvmStatic
    fun main(args: Array<String>) {
        val requests = DataInputStream(System.`in`)
        val responses = DataOutputStream(System.out)
        while (true) {
            val (classes, stdlib, className, mutationId, hits) = List(5) { requests.readUTF() }
            if (mutationId.isNotEmpty()) {
                System.setProperty(ID_PROPERTY, mutationId)
                System.setProperty(HITS_PROPERTY, hits)
            } else {
                listOf(ID_PROPERTY, HITS_PROPERTY).forEach(System::clearProperty)
            }
            val output = LimitedOutput()
            System.setOut(PrintStream(output, true))
            val runner = thread { runMain(listOf(classes, stdlib), className) }
            runner.join(TIME_LIMIT_MILLIS)
            if (runner.isAlive) Runtime.getRuntime().halt(1)
            responses.writeInt(output.size())
            output.writeTo(responses)
            responses.flush()
        }
    }

    private fun runMain(classpath: List<String>, className: String) {
        val urls = classpath.map { File(it).toURI().toURL() }.toTypedArray()
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            val main = loader.loadClass(className).getMethod("main")
            try {
                main.invoke(null)
            } catch (e: Throwable) {
                println(UNCAUGHT + (e.cause ?: e).javaClass.simpleName)
            }
        }
    }
}

private class LimitedOutput : ByteArrayOutputStream() {
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (size() > MAX_OUTPUT_BYTES) Runtime.getRuntime().halt(1)
        super.write(bytes, offset, length)
    }
}
