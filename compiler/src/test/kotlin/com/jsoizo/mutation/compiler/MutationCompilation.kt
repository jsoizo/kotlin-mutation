package com.jsoizo.mutation.compiler

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler

private val stdlib = File(Unit::class.java.protectionDomain.codeSource.location.toURI()).path

internal class CompiledProgram(
    val manifest: List<JsonObject>,
    val skippedSources: List<String>,
    private val classes: File,
) {
    fun run(mutationId: Int?): ProgramRun {
        val hits = Files.createTempDirectory(classes.toPath().parent, "hits").toFile()
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path,
            "-classpath", listOf(classes.path, stdlib).joinToString(File.pathSeparator), "JvmKt",
        ).redirectErrorStream(true).apply {
            environment() -= listOf("KOTLIN_MUTATION_ID", "KOTLIN_MUTATION_HITS")
            if (mutationId != null) {
                environment() += mapOf("KOTLIN_MUTATION_ID" to "$mutationId", "KOTLIN_MUTATION_HITS" to hits.path)
            }
        }.start()
        val output = process.inputStream.bufferedReader().readLines()
        assertEquals(0, process.waitFor(), output.joinToString("\n"))
        return ProgramRun(output, hits.list().orEmpty().map(String::toInt).toSet())
    }
}

internal class ProgramRun(val output: List<String>, val hits: Set<Int>)

internal fun compile(
    directory: File,
    common: String = "",
    jvm: String,
    sourceRoot: File = directory,
    extraSources: List<File> = emptyList(),
    plugin: File = File(System.getProperty("compilerPlugin")),
): CompiledProgram {
    val commonFile = sourceRoot.resolve("Common.kt").apply { writeText(common) }
    val jvmFile = sourceRoot.resolve("Jvm.kt").apply { writeText(jvm) }
    val runtime = File(System.getProperty("runtimeSources"))
    val manifest = directory.resolve("manifest.json")
    val classes = directory.resolve("classes")
    val sources = listOf(
        "common" to commonFile, "common" to runtime.resolve("common.kt"),
        "jvm" to jvmFile, "jvm" to runtime.resolve("jvm.kt"),
    ) + extraSources.map { "jvm" to it }
    val log = ByteArrayOutputStream()
    val exitCode = K2JVMCompiler().exec(
        PrintStream(log),
        "-no-stdlib", "-no-reflect", "-classpath", stdlib,
        "-Xmulti-platform", "-Xfragments=common,jvm", "-Xfragment-refines=jvm:common",
        "-Xfragment-sources=" + sources.joinToString(",") { (fragment, file) -> "$fragment:${file.path}" },
        "-Xverify-ir=error", "-Xplugin=${plugin.path}",
        "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.path}",
        "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${sourceRoot.path}",
        "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${runtime.path}",
        "-d", classes.path,
        *sources.map { (_, file) -> file.path }.toTypedArray(),
    )
    assertEquals(ExitCode.OK, exitCode, log.toString())
    val content = Json.parseToJsonElement(manifest.readText()).jsonObject
    return CompiledProgram(
        manifest = content.getValue("mutations").jsonArray.map { it.jsonObject },
        skippedSources = content.getValue("skippedSources").jsonArray.map { it.jsonPrimitive.content },
        classes = classes,
    )
}

internal fun record(
    id: Int, line: Int, column: Int, endLine: Int, endColumn: Int, original: String, replacement: String,
    file: String = "Jvm.kt",
) = buildJsonObject {
    put("id", id)
    put("file", file)
    put("line", line)
    put("column", column)
    put("endLine", endLine)
    put("endColumn", endColumn)
    put("mutatorName", "EqualityOperator")
    put("original", original)
    put("replacement", replacement)
}
