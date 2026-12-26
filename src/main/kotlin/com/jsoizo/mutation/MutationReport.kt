package com.jsoizo.mutation

import com.jsoizo.mutation.contract.Mutation
import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.TD
import kotlinx.html.body
import kotlinx.html.code
import kotlinx.html.h1
import kotlinx.html.head
import kotlinx.html.html
import kotlinx.html.lang
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.p
import kotlinx.html.small
import kotlinx.html.span
import kotlinx.html.stream.appendHTML
import kotlinx.html.style
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.title
import kotlinx.html.tr
import kotlinx.html.unsafe
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal object MutationReport {
    private val json = Json { prettyPrint = true }
    private val stylesheet by lazy {
        checkNotNull(javaClass.getResourceAsStream("report.css")).use { it.reader().readText() }
    }

    private val mutationOrder = compareBy(
        Mutation::file, Mutation::line, Mutation::column, Mutation::endLine, Mutation::endColumn,
        { it.mutatorName.name }, Mutation::replacement,
    )

    private fun files(output: File) = listOf(File(output, "report.json"), File(output, "report.html"))

    /** Without this, a run that stops early leaves the report of an earlier run. */
    fun delete(output: File) = files(output).forEach { Files.deleteIfExists(it.toPath()) }

    fun write(
        output: File,
        projectDir: File,
        targets: Map<String, TargetResult>,
        excludedTests: List<String> = emptyList(),
        excludedOperators: List<String> = emptyList(),
        excludedCalls: List<String> = emptyList(),
    ) {
        val exclusions = mapOf("tests" to excludedTests, "operators" to excludedOperators, "calls" to excludedCalls)
        val report = Report(
            schemaVersion = 1, excludedTests, excludedOperators, excludedCalls, targets.mapValues { (_, target) -> target.toReport() },
        )
        Files.createDirectories(output.toPath())
        val (jsonFile, htmlFile) = files(output)
        jsonFile.writeText(json.encodeToString(report) + "\n")
        htmlFile.writeText(render(projectDir, targets, exclusions))
    }

    private fun render(projectDir: File, targets: Map<String, TargetResult>, exclusions: Map<String, List<String>>): String {
        val verdicts = targets.mapValues { (_, target) ->
            when (target) {
                is TargetResult.ManifestUnavailable -> emptyMap()
                is TargetResult.ManifestLoaded -> target.mutants.associate { it.mutation to it.verdict }
            }
        }
        val mutations = verdicts.values.flatMap { it.keys }.distinct().sortedWith(mutationOrder)
        val sources = mutations.map { it.file }.distinct().associateWith { readSource(projectDir, it) }
        return buildString {
            appendLine("<!doctype html>")
            appendHTML(prettyPrint = false).html {
                lang = "en"
                head {
                    meta(charset = "utf-8")
                    meta(name = "viewport", content = "width=device-width, initial-scale=1")
                    title("Kotlin mutation report")
                    style { unsafe { +stylesheet } }
                }
                body {
                    h1 { +"Kotlin mutation report" }
                    p {
                        +targets.entries.joinToString(" · ") { (name, target) -> target.headline(name) }
                    }
                    exclusions.filterValues { it.isNotEmpty() }.forEach { (kind, excluded) ->
                        p { +"Excluded $kind: ${excluded.joinToString(", ")}" }
                    }
                    targets.flatMap { (name, target) -> target.warnings(name) }.forEach { p { +it } }
                    main {
                        table {
                            thead {
                                tr {
                                    th { +"Source" }
                                    targets.keys.forEach { th { +it } }
                                }
                            }
                            tbody {
                                mutations.forEach { mutation ->
                                    val line = sources.getValue(mutation.file).getOrNull(mutation.line - 1)
                                    tr {
                                        td {
                                            small { +"${mutation.file}:${mutation.line}:${mutation.column}" }
                                            code { +(line?.trim { Character.isWhitespace(it) } ?: "Source unavailable") }
                                            small { +mutation.mutatorName.name }
                                            code { +"${mutation.original} → ${mutation.replacement}" }
                                        }
                                        targets.forEach { (name, target) ->
                                            td { result(target, verdicts.getValue(name)[mutation]) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    p {
                        inlineCode("SURVIVED")
                        +": all tests passed with the mutation. "
                        inlineCode("NO_COVERAGE")
                        +": the baseline run (the tests without mutations) never reached a state where the mutation could change the result. "
                        inlineCode("ABSENT")
                        +": no matching entry in this target's manifest."
                    }
                }
            }
            appendLine()
        }
    }

    private fun TD.result(target: TargetResult, verdict: MutationVerdict?) {
        val (status, reason) = when {
            verdict != null -> verdict.status.name to verdict.reasonText()
            target is TargetResult.ManifestUnavailable -> MutantStatus.ERROR.name to target.summary
            else -> "ABSENT" to null
        }
        span(status) { +status }
        reason?.let { p { +it } }
        verdict?.failedTests().orEmpty().forEach { code { +it } }
    }

    private fun FlowOrPhrasingContent.inlineCode(text: String) = code {
        style = "display:inline"
        +text
    }

    private fun readSource(projectDir: File, file: String): List<String> {
        return try {
            val root = projectDir.toPath().toRealPath()
            val relative = Path.of(file)
            val source = root.resolve(relative).normalize()
            if (relative.isAbsolute || !source.startsWith(root)) {
                return emptyList()
            }
            val realSource = source.toRealPath()
            if (realSource.startsWith(root) && Files.isRegularFile(realSource)) {
                Files.readAllLines(realSource)
            } else {
                emptyList()
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: InvalidPathException) {
            emptyList()
        }
    }
}
