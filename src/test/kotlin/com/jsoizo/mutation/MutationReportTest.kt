package com.jsoizo.mutation

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MutationReportTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun writesReportWithOptionalJsonFieldsAndRowsGroupedByMutation() {
        val source = File(directory, "Logic.kt")
        source.writeText("  val less = a < b && c > d  \nval again = e < f\n")
        val output = File(directory, "reports")
        val targets = linkedMapOf(
            "jvm" to TargetResult(
                Outcome(Status.PASSED, log = "jvm/0.log"),
                listOf(
                    Mutant(2, source.name, 2, 15, 2, 20, "EqualityOperator", "e < f", "e <= f", Status.NO_COVERAGE),
                    Mutant(1, source.name, 1, 14, 1, 19, "EqualityOperator", "a < b", "a <= b", Status.KILLED, log = "jvm/1.log"),
                ),
            ),
            "native<&>" to TargetResult(
                Outcome(Status.PASSED),
                listOf(
                    Mutant(
                        3, source.name, 1, 14, 1, 19, "EqualityOperator", "a < b", "a <= b", Status.ERROR,
                        reason = "test inventory differs from baseline",
                    ),
                ),
            ),
        )

        MutationReport.write(output, directory, targets)

        val report = File(output, "report.json").readText()
        val expected = Json.parseToJsonElement(
            """
            {
              "schemaVersion": 1,
              "targets": {
                "jvm": {
                  "baseline": {"status": "PASSED", "log": "jvm/0.log"},
                  "mutants": [
                    {"id": 2, "file": "Logic.kt", "line": 2, "column": 15, "endLine": 2, "endColumn": 20,
                     "mutatorName": "EqualityOperator", "original": "e < f", "replacement": "e <= f", "status": "NO_COVERAGE"},
                    {"id": 1, "file": "Logic.kt", "line": 1, "column": 14, "endLine": 1, "endColumn": 19,
                     "mutatorName": "EqualityOperator", "original": "a < b", "replacement": "a <= b", "status": "KILLED", "log": "jvm/1.log"}
                  ]
                },
                "native<&>": {
                  "baseline": {"status": "PASSED"},
                  "mutants": [
                    {"id": 3, "file": "Logic.kt", "line": 1, "column": 14, "endLine": 1, "endColumn": 19,
                     "mutatorName": "EqualityOperator", "original": "a < b", "replacement": "a <= b", "status": "ERROR",
                     "reason": "test inventory differs from baseline"}
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals(expected, Json.parseToJsonElement(report))
        assertTrue(report.endsWith("\n"))

        val html = File(output, "report.html").readText()
        assertTrue(html.contains("<th>Source</th><th>jvm</th><th>native&lt;&amp;&gt;</th>"))
        assertTrue(html.contains("jvm baseline: PASSED · native&lt;&amp;&gt; baseline: PASSED"))
        val firstRow = """<tr><td><small>Logic.kt:1:14</small><code>val less = a &lt; b &amp;&amp; c &gt; d</code>""" +
            """<small>EqualityOperator</small><code>a &lt; b → a &lt;= b</code></td>""" +
            """<td><span class="KILLED">KILLED</span></td><td><span class="ERROR">ERROR</span></td></tr>"""
        val secondRow = """<tr><td><small>Logic.kt:2:15</small><code>val again = e &lt; f</code>""" +
            """<small>EqualityOperator</small><code>e &lt; f → e &lt;= f</code></td>""" +
            """<td><span class="NO_COVERAGE">NO_COVERAGE</span></td><td><span class="ABSENT">ABSENT</span></td></tr>"""
        assertTrue(html.contains("<tbody>$firstRow$secondRow</tbody>"))
    }

    @Test
    fun separatesMutantsThatStartAtTheSamePosition() {
        File(directory, "Logic.kt").writeText("a ?: b ?: c\n")
        fun mutant(
            id: Int, endColumn: Int, mutatorName: String, original: String, replacement: String, status: Status,
            endLine: Int = 1,
        ) =
            Mutant(id, "Logic.kt", 1, 1, endLine, endColumn, mutatorName, original, replacement, status)
        val targets = mapOf(
            "jvm" to TargetResult(
                Outcome(Status.PASSED),
                listOf(
                    mutant(1, 12, "LogicalOperator", "a ?: b ?: c", "c", Status.KILLED),
                    mutant(2, 12, "LogicalOperator", "a ?: b ?: c", "b", Status.KILLED),
                    mutant(3, 7, "LogicalOperator", "a ?: b", "b", Status.SURVIVED),
                    mutant(5, 7, "LogicalOperator", "a ?:\nb", "b", Status.TIMEOUT, endLine = 2),
                    mutant(4, 7, "<NULL>", "a ?: b", "b", Status.NO_COVERAGE),
                ),
            ),
        )

        MutationReport.write(directory, directory, targets)

        val html = File(directory, "report.html").readText()
        fun row(mutatorName: String, change: String, status: Status) =
            "<tr><td><small>Logic.kt:1:1</small><code>a ?: b ?: c</code><small>$mutatorName</small><code>$change</code></td>" +
                """<td><span class="$status">$status</span></td></tr>"""
        val rows = listOf(
            row("&lt;NULL&gt;", "a ?: b → b", Status.NO_COVERAGE),
            row("LogicalOperator", "a ?: b → b", Status.SURVIVED),
            row("LogicalOperator", "a ?: b ?: c → b", Status.KILLED),
            row("LogicalOperator", "a ?: b ?: c → c", Status.KILLED),
            row("LogicalOperator", "a ?:\nb → b", Status.TIMEOUT),
        )
        assertTrue(html.contains("<tbody>${rows.joinToString("")}</tbody>"))
    }

    @Test
    fun displaysSourceUnavailableWhenLocationIsOutsideProject() {
        val projectDir = File(directory, "project").also { it.mkdir() }
        File(directory, "Outside.kt").writeText("external content")
        val targets = mapOf(
            "jvm" to TargetResult(
                Outcome(Status.PASSED),
                listOf(Mutant(1, "../Outside.kt", 1, 1, 1, 6, "EqualityOperator", "a < b", "a <= b", Status.KILLED)),
            ),
        )

        MutationReport.write(directory, projectDir, targets)

        val html = File(directory, "report.html").readText()
        assertTrue(html.contains("<small>../Outside.kt:1:1</small><code>Source unavailable</code>"))
    }
}
