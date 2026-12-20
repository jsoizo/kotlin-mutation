package io.github.jsoizo.mutation

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MutationReportTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun writesReportWithOptionalJsonFieldsAndRowsGroupedBySourceLocation() {
        val source = File(directory, "Logic.kt")
        source.writeText("  val less = a < b && c > d  \nval again = e < f\n")
        val output = File(directory, "reports")
        val targets = linkedMapOf(
            "jvm" to TargetResult(
                Outcome(Status.PASSED, log = "jvm/0.log"),
                listOf(
                    Mutant(2, source.name, 2, 15, Status.NO_COVERAGE),
                    Mutant(1, source.name, 1, 16, Status.KILLED, log = "jvm/1.log"),
                ),
            ),
            "native<&>" to TargetResult(
                Outcome(Status.PASSED),
                listOf(Mutant(3, source.name, 1, 16, Status.ERROR, reason = "test inventory differs from baseline")),
            ),
        )

        MutationReport.write(output, directory, targets)

        val report = File(output, "report.json").readText()
        val expected = JsonParser.parseString(
            """
            {
              "targets": {
                "jvm": {
                  "baseline": {"status": "PASSED", "log": "jvm/0.log"},
                  "mutants": [
                    {"id": 2, "file": "Logic.kt", "line": 2, "column": 15, "status": "NO_COVERAGE"},
                    {"id": 1, "file": "Logic.kt", "line": 1, "column": 16, "status": "KILLED", "log": "jvm/1.log"}
                  ]
                },
                "native<&>": {
                  "baseline": {"status": "PASSED"},
                  "mutants": [
                    {"id": 3, "file": "Logic.kt", "line": 1, "column": 16, "status": "ERROR",
                     "reason": "test inventory differs from baseline"}
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals(expected, JsonParser.parseString(report))
        assertTrue(report.endsWith("\n"))

        val html = File(output, "report.html").readText()
        assertTrue(html.contains("<th>Source</th><th>jvm</th><th>native&lt;&amp;&gt;</th>"))
        assertTrue(html.contains("jvm baseline: PASSED · native&lt;&amp;&gt; baseline: PASSED"))
        val firstRow = """<tr><td><small>Logic.kt:1:16</small><code>val less = a &lt; b &amp;&amp; c &gt; d</code></td>""" +
            """<td><span class="KILLED">KILLED</span></td><td><span class="ERROR">ERROR</span></td></tr>"""
        val secondRow = """<tr><td><small>Logic.kt:2:15</small><code>val again = e &lt; f</code></td>""" +
            """<td><span class="NO_COVERAGE">NO_COVERAGE</span></td><td><span class="ABSENT">ABSENT</span></td></tr>"""
        assertTrue(html.contains("<tbody>$firstRow\n$secondRow</tbody>"))
    }

    @Test
    fun displaysSourceUnavailableWhenLocationIsOutsideProject() {
        val projectDir = File(directory, "project").also { it.mkdir() }
        File(directory, "Outside.kt").writeText("external content")
        val targets = mapOf(
            "jvm" to TargetResult(Outcome(Status.PASSED), listOf(Mutant(1, "../Outside.kt", 1, 1, Status.KILLED))),
        )

        MutationReport.write(directory, projectDir, targets)

        val html = File(directory, "report.html").readText()
        assertTrue(html.contains("<small>../Outside.kt:1:1</small><code>Source unavailable</code>"))
    }
}
