package io.github.jsoizo.mutation

import com.google.gson.GsonBuilder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal object MutationReport {
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun write(output: File, projectDir: File, targets: Map<String, TargetResult>) {
        Files.createDirectories(output.toPath())
        File(output, "report.json").writeText(gson.toJson(mapOf("targets" to targets)) + "\n")
        File(output, "report.html").writeText(render(projectDir, targets))
    }

    private fun render(projectDir: File, targets: Map<String, TargetResult>): String {
        val rows = mutableMapOf<Location, MutableMap<String, Mutant>>()
        for ((name, target) in targets) {
            for (mutant in target.mutants) {
                val location = Location(mutant.file, mutant.line, mutant.column)
                rows.getOrPut(location) { mutableMapOf() }[name] = mutant
            }
        }

        val headings = targets.keys.joinToString("") { name -> "<th>${escape(name)}</th>" }
        val baselines = targets.entries.joinToString(" · ") { (name, target) ->
            "${escape(name)} baseline: ${target.baseline.status.name}"
        }

        val sources = mutableMapOf<String, List<String>>()
        val locations = rows.keys.sortedWith(compareBy(Location::file, Location::line, Location::column))
        val body = locations.joinToString("\n") { location ->
            val (file, line, column) = location
            val lines = sources.getOrPut(file) { readSource(projectDir, file) }
            val source = lines.getOrNull(line - 1)?.trim { Character.isWhitespace(it) } ?: "Source unavailable"
            val statuses = rows.getValue(location)
            val cells = targets.keys.joinToString("") { name ->
                val mutant = statuses[name]
                val status = mutant?.status?.name ?: "ABSENT"
                val failures = mutant?.failedTests.orEmpty().joinToString("") { "<code>${escape(it)}</code>" }
                """<td><span class="$status">$status</span>$failures</td>"""
            }
            "<tr><td><small>${escape(file)}:$line:$column</small><code>${escape(source)}</code></td>$cells</tr>"
        }

        return """<!doctype html>
<html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Kotlin mutation report</title>
<style>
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
</style>
<h1>Kotlin mutation report</h1>
<p>Boundary mutation · <code style="display:inline">&lt;</code> replaced with <code style="display:inline">&lt;=</code> on <code style="display:inline">Int</code> comparisons</p>
<p>$baselines</p>
<main><table><thead><tr><th>Source</th>$headings</tr></thead>
<tbody>$body</tbody></table></main>
<p><code style="display:inline">SURVIVED</code>: all tests passed with the mutation. <code style="display:inline">NO_COVERAGE</code>: the baseline run never executed this comparison. <code style="display:inline">ABSENT</code>: no matching entry in this target's manifest.</p></html>
"""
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

    private fun escape(value: String): String =
        value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    private data class Location(val file: String, val line: Int, val column: Int)
}
