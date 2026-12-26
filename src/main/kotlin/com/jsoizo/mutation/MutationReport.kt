package com.jsoizo.mutation

import com.jsoizo.mutation.contract.MutatorName
import kotlinx.html.FlowOrPhrasingContent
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
        MutationKey::file, MutationKey::line, MutationKey::column, MutationKey::endLine, MutationKey::endColumn,
        MutationKey::mutatorName, MutationKey::replacement,
    )

    fun write(
        output: File,
        projectDir: File,
        targets: Map<String, ReportTarget>,
        excludedTests: List<String> = emptyList(),
        excludedOperators: List<String> = emptyList(),
        excludedCalls: List<String> = emptyList(),
    ) {
        val report = Report(schemaVersion = 1, excludedTests, excludedOperators, excludedCalls, targets)
        Files.createDirectories(output.toPath())
        File(output, "report.json").writeText(json.encodeToString(report) + "\n")
        File(output, "report.html").writeText(render(projectDir, report))
    }

    private fun render(projectDir: File, report: Report): String {
        val targets = report.targets
        val rows = targets.entries
            .flatMap { (name, target) -> target.mutants.map { name to it } }
            .groupBy { (_, mutant) -> mutant.mutationKey }
            .mapValues { (_, mutants) -> mutants.toMap() }
            .toList()
            .sortedWith(compareBy(mutationOrder) { (mutation, _) -> mutation })
        val sources = rows.map { (mutation, _) -> mutation.file }.distinct().associateWith { readSource(projectDir, it) }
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
                    mapOf(
                        "tests" to report.excludedTests,
                        "operators" to report.excludedOperators,
                        "calls" to report.excludedCalls,
                    ).filterValues { it.isNotEmpty() }.forEach { (kind, excluded) ->
                        p { +"Excluded $kind: ${excluded.joinToString(", ")}" }
                    }
                    targets.forEach { (name, target) ->
                        if (target.skippedSources.isNotEmpty()) {
                            p {
                                +"$name skipped sources outside the module directory: "
                                +target.skippedSources.joinToString(", ")
                            }
                        }
                    }
                    main {
                        table {
                            thead {
                                tr {
                                    th { +"Source" }
                                    targets.keys.forEach { th { +it } }
                                }
                            }
                            tbody {
                                rows.forEach { (mutation, mutants) ->
                                    val (file, line, column) = mutation
                                    tr {
                                        td {
                                            small { +"$file:$line:$column" }
                                            code {
                                                +(sources.getValue(file).getOrNull(line - 1)?.trim { Character.isWhitespace(it) }
                                                    ?: "Source unavailable")
                                            }
                                            small { +mutation.mutatorName.name }
                                            code { +"${mutants.values.first().original} → ${mutation.replacement}" }
                                        }
                                        targets.forEach { (name, target) ->
                                            val mutant = mutants[name]
                                            val reason = if (mutant == null) target.manifestError?.summary else mutant.reason
                                            val status = mutant?.status?.name ?: if (reason == null) "ABSENT" else ReportStatus.ERROR.name
                                            td {
                                                span(status) { +status }
                                                reason?.let { p { +it } }
                                                mutant?.failedTests.orEmpty().forEach { code { +it } }
                                            }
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

    private val ReportMutant.mutationKey: MutationKey
        get() = MutationKey(file, line, column, endLine, endColumn, mutatorName, replacement)

    private data class MutationKey(
        val file: String,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
        val mutatorName: MutatorName,
        val replacement: String,
    )
}
