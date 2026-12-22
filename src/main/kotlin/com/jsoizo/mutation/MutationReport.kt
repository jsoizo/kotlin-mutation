package com.jsoizo.mutation

import com.google.gson.GsonBuilder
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
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal object MutationReport {
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun write(output: File, projectDir: File, targets: Map<String, TargetResult>) {
        Files.createDirectories(output.toPath())
        File(output, "report.json").writeText(gson.toJson(mapOf("schemaVersion" to 1, "targets" to targets)) + "\n")
        File(output, "report.html").writeText(render(projectDir, targets))
    }

    private fun render(projectDir: File, targets: Map<String, TargetResult>): String {
        val rows = mutableMapOf<Mutation, MutableMap<String, Mutant>>()
        for ((name, target) in targets) {
            for (mutant in target.mutants) {
                val mutation = Mutation(
                    mutant.file, mutant.line, mutant.column, mutant.endLine, mutant.endColumn,
                    mutant.mutatorName, mutant.replacement,
                )
                rows.getOrPut(mutation) { mutableMapOf() }[name] = mutant
            }
        }

        val sources = mutableMapOf<String, List<String>>()
        val mutations = rows.keys.sortedWith(
            compareBy(
                Mutation::file, Mutation::line, Mutation::column, Mutation::endLine, Mutation::endColumn,
                Mutation::mutatorName, Mutation::replacement,
            ),
        )
        return buildString {
            appendLine("<!doctype html>")
            appendHTML(prettyPrint = false).html {
                lang = "en"
                head {
                    meta(charset = "utf-8")
                    meta(name = "viewport", content = "width=device-width, initial-scale=1")
                    title("Kotlin mutation report")
                    style { unsafe { +STYLE } }
                }
                body {
                    h1 { +"Kotlin mutation report" }
                    p {
                        +targets.entries.joinToString(" · ") { (name, target) ->
                            "$name baseline: ${target.baseline.status}"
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
                                mutations.forEach { mutation ->
                                    val (file, line, column) = mutation
                                    val lines = sources.getOrPut(file) { readSource(projectDir, file) }
                                    val statuses = rows.getValue(mutation)
                                    tr {
                                        td {
                                            small { +"$file:$line:$column" }
                                            code {
                                                +(lines.getOrNull(line - 1)?.trim { Character.isWhitespace(it) }
                                                    ?: "Source unavailable")
                                            }
                                            small { +mutation.mutatorName }
                                            code { +"${statuses.values.first().original} → ${mutation.replacement}" }
                                        }
                                        targets.keys.forEach { name ->
                                            val mutant = statuses[name]
                                            val status = mutant?.status?.name ?: "ABSENT"
                                            td {
                                                span(status) { +status }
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
                        +": the baseline run never executed this comparison. "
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

    private const val STYLE = """
body {margin:5vw auto;max-width:1120px;padding:0 24px;background:#f5f7fb;color:#182d45;font:16px system-ui}
main {overflow:auto;border-radius:14px;background:white}
table {width:100%;border-collapse:collapse;text-align:left}
th,td {padding:18px;border-bottom:1px solid #e4eaf2}
th {background:#1c3451;color:white}
small,p {color:#475569}
code {display:block;margin-top:6px;white-space:nowrap}
span {font-size:12px;font-weight:650;padding:5px 9px;border-radius:5px;background:#e4eaf2}
.KILLED {background:#ddf5ee;color:#006a60}
.SURVIVED {background:#ffecdb;color:#913d17}
.ERROR,.TIMEOUT {background:#fee2e2;color:#991b1b}
"""

    private data class Mutation(
        val file: String,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
        val mutatorName: String,
        val replacement: String,
    )
}
