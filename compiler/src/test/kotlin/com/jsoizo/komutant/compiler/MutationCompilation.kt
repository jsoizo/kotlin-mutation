@file:OptIn(org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi::class)

package com.jsoizo.komutant.compiler

import com.jsoizo.komutant.contract.COMPILER_PLUGIN_ID
import com.jsoizo.komutant.contract.CompilerOption
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.junit.jupiter.api.condition.DisabledIfSystemProperty

internal val testedStdlib = System.getProperty("testedStdlib")

internal class CompiledProgram(
    val manifest: List<JsonObject>,
    val skippedSources: List<String>,
    val unmatchedIncludes: List<String>,
    val skippedMutations: List<String>,
    val suppressedMutations: List<String>,
    val classes: File,
) {
    fun run(mutationId: Int?): ProgramRun {
        val hits = Files.createTempDirectory(classes.toPath().parent, "hits").toFile()
        val process =
            ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/java").path,
                    "-classpath",
                    listOf(classes.path, testedStdlib).joinToString(File.pathSeparator),
                    "JvmKt",
                )
                .redirectErrorStream(true)
                .apply {
                    environment() -= listOf("KOMUTANT_ID", "KOMUTANT_HITS")
                    if (mutationId != null) {
                        environment() += mapOf("KOMUTANT_ID" to "$mutationId", "KOMUTANT_HITS" to hits.path)
                    }
                }
                .start()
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
    operators: List<String> = emptyList(),
    excludedOperators: List<String> = emptyList(),
    excludedCalls: List<String> = emptyList(),
    includedFiles: List<String> = emptyList(),
    excludedFiles: List<String> = emptyList(),
    sourceRoot: File = directory,
    extraSources: List<File> = emptyList(),
    classpath: List<File> = emptyList(),
    plugin: File = File(System.getProperty("compilerPlugin")),
): CompiledProgram {
    val commonFile = sourceRoot.resolve("Common.kt").apply { writeText(common) }
    val jvmFile = sourceRoot.resolve("Jvm.kt").apply { writeText(jvm) }
    val runtime = File(System.getProperty("runtimeSources"))
    val manifest = directory.resolve("manifest.json")
    val classes = directory.resolve("classes")
    val sources =
        listOf(
            "common" to commonFile,
            "jvm" to jvmFile,
            "jvm" to runtime.resolve("common.kt"),
            "jvm" to runtime.resolve("jvm.kt"),
        ) + extraSources.map { "jvm" to it }
    val log = ByteArrayOutputStream()
    val exitCode =
        K2JVMCompiler()
            .exec(
                PrintStream(log),
                "-no-stdlib",
                "-no-reflect",
                "-classpath",
                (listOf(testedStdlib) + classpath).joinToString(File.pathSeparator),
                "-Xmulti-platform",
                "-Xfragments=common,jvm",
                "-Xfragment-refines=jvm:common",
                "-Xfragment-sources=" + sources.joinToString(",") { (fragment, file) -> "$fragment:${file.path}" },
                "-Xverify-ir=error",
                "-Xplugin=${plugin.path}",
                *listOf(
                        CompilerOption.MANIFEST.arguments(manifest.path),
                        CompilerOption.SOURCE_ROOT.arguments(sourceRoot.path),
                        CompilerOption.BUILD_ROOT.arguments(runtime.path),
                        operators.flatMap(CompilerOption.OPERATOR::arguments),
                        excludedOperators.flatMap(CompilerOption.EXCLUDED_OPERATOR::arguments),
                        excludedCalls.flatMap(CompilerOption.EXCLUDED_CALL::arguments),
                        includedFiles.flatMap(CompilerOption.INCLUDED_FILE::arguments),
                        excludedFiles.flatMap(CompilerOption.EXCLUDED_FILE::arguments),
                    )
                    .flatten()
                    .toTypedArray(),
                "-d",
                classes.path,
                *sources.map { (_, file) -> file.path }.toTypedArray(),
            )
    assertEquals(ExitCode.OK, exitCode, log.toString())
    val content = Json.parseToJsonElement(manifest.readText()).jsonObject
    return CompiledProgram(
        manifest =
            content.getValue("mutations").jsonArray.map { entry ->
                val fields = entry.jsonObject
                JsonObject(mapOf("id" to fields.getValue("id")) + fields.getValue("mutation").jsonObject)
            },
        skippedSources = content.getValue("skippedSources").jsonArray.map { it.jsonPrimitive.content },
        unmatchedIncludes = content["unmatchedIncludes"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
        skippedMutations =
            content["skippedMutations"]
                ?.jsonArray
                .orEmpty()
                .map { it.jsonObject }
                .map { "${it.text("file")}:${it.text("line")}:${it.text("column")}" },
        suppressedMutations =
            content["suppressedMutations"]
                ?.jsonArray
                .orEmpty()
                .map { it.jsonObject }
                .map { "${it.text("file")}:${it.text("line")} ${it.text("replacement")}" },
        classes = classes,
    )
}

internal val JsonObject.id
    get() = getValue("id").jsonPrimitive.int

internal fun JsonObject.text(field: String) = getValue(field).jsonPrimitive.content

internal fun List<JsonObject>.changes(): List<Pair<String, String>> = map {
    it.text("original") to it.text("replacement")
}

internal fun CompiledProgram.assertMutantOutputs(
    original: List<String>,
    vararg mutants: Pair<Pair<String, String>, List<String>>,
) {
    assertEquals(original, run(mutationId = null).output)
    val baseline = run(mutationId = 0)
    assertEquals(original, baseline.output)
    assertEquals(manifest.map { it.id }.toSet(), baseline.hits)

    fun changed(lines: List<String>): List<String> {
        val byFirstWord = lines.associateBy { it.substringBefore(' ') }
        return original.map { line -> byFirstWord[line.substringBefore(' ')] ?: line }
    }
    assertEquals(
        mutants.map { (change, lines) -> change to changed(lines) },
        manifest.changes().zip(manifest.map { run(it.id).output }),
    )
}

@DisabledIfSystemProperty(
    named = "kotlinVersion",
    matches = """2\.3\..*""",
    disabledReason = "The operators of this test are compiled with Kotlin 2.5 and do not link with 2.3",
)
internal annotation class UsesTestPlugin

internal fun testPlugin(directory: File, registrar: KClass<out TestOperatorsRegistrar>): File =
    directory.resolve("plugin").also { plugin ->
        mapOf(
                CommandLineProcessor::class to MutationCommandLineProcessor::class,
                CompilerPluginRegistrar::class to registrar,
            )
            .forEach { (service, implementation) ->
                plugin
                    .resolve("META-INF/services/${service.java.name}")
                    .apply { parentFile.mkdirs() }
                    .writeText(implementation.java.name)
            }
    }

abstract class TestOperatorsRegistrar
internal constructor(
    private val finders: List<MutantFinder>? = null,
    private val skipsRequiredCode: Boolean = true,
    private val previousPlugin: IrGenerationExtension? = null,
    private val nextPlugin: IrGenerationExtension? = null,
) : CompilerPluginRegistrar() {
    override val pluginId = COMPILER_PLUGIN_ID
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val extension =
            MutationIrExtension(
                configuration.getNotNull(manifestPath),
                configuration.getNotNull(sourceRootPath),
                configuration.getNotNull(buildRootPath),
                finders ?: configuration.getNotNull(selectedOperators).map { it.finder },
                configuration.compilerMessages,
                skipsRequiredCode,
            )
        previousPlugin?.let { IrGenerationExtension.registerExtension(it) }
        IrGenerationExtension.registerExtension(extension)
        nextPlugin?.let { IrGenerationExtension.registerExtension(it) }
    }
}

internal fun record(
    id: Int,
    line: Int,
    column: Int,
    endLine: Int,
    endColumn: Int,
    original: String,
    replacement: String,
    file: String = "Jvm.kt",
    mutatorName: String = "EqualityOperator",
) = buildJsonObject {
    put("id", id)
    put("file", file)
    put("line", line)
    put("column", column)
    put("endLine", endLine)
    put("endColumn", endColumn)
    put("mutatorName", mutatorName)
    put("original", original)
    put("replacement", replacement)
}
