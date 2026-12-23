package com.jsoizo.mutation.compiler

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class BoundaryMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun recordsRangeAndTextOfTheMutatedExpression() {
        val manifest = compile(
            common = "",
            jvm = """
                fun plain(a: Int, b: Int) = a < b
                fun commented(a: Int, b: Int) = (a) /* < /* < */ */ < (b)
                fun multiline(a: Int, b: Int) = (a // <
                    <
                    b)
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                record(1, 1, 29, 1, 34, "a < b", "a <= b"),
                record(2, 2, 33, 2, 58, "(a) /* < /* < */ */ < (b)", "(a) /* < /* < */ */ <= (b)"),
                record(3, 3, 34, 5, 6, "a // <\n    <\n    b", "a // <\n    <=\n    b"),
            ),
            manifest,
        )
    }

    @Test
    fun assignsIdsInRelativePathAndSourceOrder() {
        val nested = directory.resolve("Ahead/Last.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                    fun first(a: Int, b: Int) = a < b
                    fun later(a: Int, b: Int) = b < a
                """.trimIndent(),
            )
        }
        val manifest = compile(
            common = "fun upper(a: Int, b: Int) = b < a",
            jvm = "fun plain(a: Int, b: Int) = a < b",
            extraSources = listOf(nested),
        )

        assertEquals(
            listOf(
                record(1, 1, 29, 1, 34, "a < b", "a <= b", file = "Ahead/Last.kt"),
                record(2, 2, 29, 2, 34, "b < a", "b <= a", file = "Ahead/Last.kt"),
                record(3, 1, 29, 1, 34, "b < a", "b <= a", file = "Common.kt"),
                record(4, 1, 29, 1, 34, "a < b", "a <= b"),
            ),
            manifest,
        )
    }

    @Test
    fun skipsCopiedExpectDefaultsEvenWhenActualSourceMatches() {
        val manifest = compile(
            common = "expect fun early(hour: Int, limit: Int, early: Boolean = hour < limit): Boolean",
            jvm = """
                actual fun early(hour: Int, limit: Int, early: Boolean)/*hour < limit */: Boolean = early && hour < limit
                fun ordinary(a: Int, b: Int, early: Boolean = a < b) = early
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                record(1, 1, 94, 1, 106, "hour < limit", "hour <= limit"),
                record(2, 2, 47, 2, 52, "a < b", "a <= b"),
            ),
            manifest,
        )
    }

    @Test
    fun skipsDefaultArgumentsOfExpectDeclarations() {
        val manifest = compile(
            common = "expect fun early(hour: Int, limit: Int, early: Boolean = hour < limit): Boolean",
            jvm = """
                actual fun early(hour: Int, limit: Int, early: Boolean): Boolean = early
                fun plain(a: Int, b: Int) = a < b
            """.trimIndent(),
        )

        assertEquals(listOf(record(1, 2, 29, 2, 34, "a < b", "a <= b")), manifest)
    }

    @Test
    fun listsCompiledSourcesThatResolveOutsideTheModule() {
        val module = directory.resolve("module").apply { mkdir() }
        val shared = directory.resolve("module-shared").apply { mkdir() }
        val direct = shared.resolve("Direct.kt").apply { writeText("fun direct(a: Int, b: Int) = a < b") }
        val linked = shared.resolve("Linked.kt").apply { writeText("fun linked(a: Int, b: Int) = a < b") }
        val link = module.resolve("Link.kt")
        Files.createSymbolicLink(link.toPath(), linked.toPath())

        val manifest = compile(
            common = "",
            jvm = "fun plain(a: Int, b: Int) = a < b",
            sourceRoot = module,
            extraSources = listOf(direct, link),
        )

        assertEquals(listOf(record(1, 1, 29, 1, 34, "a < b", "a <= b")), manifest)
        val skipped = manifestContent().getValue("skippedSources").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("../module-shared/Direct.kt", "../module-shared/Linked.kt"), skipped)
    }

    private fun record(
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

    private fun compile(
        common: String,
        jvm: String,
        sourceRoot: File = directory,
        extraSources: List<File> = emptyList(),
    ): List<JsonElement> {
        val commonFile = sourceRoot.resolve("Common.kt").apply { writeText(common) }
        val jvmFile = sourceRoot.resolve("Jvm.kt").apply { writeText(jvm) }
        val select = directory.resolve("tools/Select.kt").apply {
            parentFile.mkdirs()
            writeText("package com.jsoizo.mutation.runtime\ninternal fun select(id: Int): Boolean = false\n")
        }
        val manifest = directory.resolve("manifest.json")
        val sources = listOf("common" to commonFile, "common" to select, "jvm" to jvmFile) +
            extraSources.map { "jvm" to it }
        val log = ByteArrayOutputStream()
        val exitCode = K2JVMCompiler().exec(
            PrintStream(log),
            "-no-stdlib", "-no-reflect", "-classpath", File(Unit::class.java.protectionDomain.codeSource.location.toURI()).path,
            "-Xmulti-platform", "-Xfragments=common,jvm", "-Xfragment-refines=jvm:common",
            "-Xfragment-sources=" + sources.joinToString(",") { (fragment, file) -> "$fragment:${file.path}" },
            "-Xplugin=${System.getProperty("compilerPlugin")}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.path}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${sourceRoot.path}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${select.parent}",
            "-d", directory.resolve("classes").path,
            *sources.map { (_, file) -> file.path }.toTypedArray(),
        )
        assertEquals(ExitCode.OK, exitCode, log.toString())
        return manifestContent().getValue("mutations").jsonArray
    }

    private fun manifestContent() = Json.parseToJsonElement(directory.resolve("manifest.json").readText()).jsonObject
}
