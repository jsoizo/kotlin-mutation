package com.jsoizo.mutation

import com.jsoizo.mutation.contract.Mutation
import com.jsoizo.mutation.contract.MutatorName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MutationReportTest {
    @TempDir
    lateinit var directory: File

    private val tests = mapOf(TestCase("Boundary", "equal", skipped = false) to 1)

    private fun manifestLoaded(
        baseline: BaselineResult,
        mutants: List<MutantResult>,
        skippedSources: List<String> = emptyList(),
        finalBaseline: BaselineResult? = null,
    ) = TargetResult.ManifestLoaded(baseline, mutants, skippedSources, finalBaseline)

    @Test
    fun writesReportWithOptionalJsonFieldsAndRowsGroupedByMutation() {
        val source = File(directory, "Logic.kt")
        source.writeText("  val less = a < b && c > d  \nval again = e < f\n")
        val output = File(directory, "reports")
        val targets = linkedMapOf(
            "jvm" to manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, setOf(1)),
                listOf(
                    MutantResult(
                        2, Mutation(source.name, 2, 15, 2, 20, MutatorName.EqualityOperator, "e < f", "e <= f"),
                        MutationVerdict.NoCoverage,
                    ),
                    MutantResult(
                        1, Mutation(source.name, 1, 14, 1, 19, MutatorName.EqualityOperator, "a < b", "a <= b"),
                        MutationVerdict.Killed("jvm/1.log", KillCause.TestFailures(listOf("Boundary.equal")), false),
                    ),
                ),
            ),
            "native<&>" to manifestLoaded(
                BaselineResult.Passed("native/baseline.log", tests, setOf(3)),
                listOf(
                    MutantResult(
                        3, Mutation(source.name, 1, 14, 1, 19, MutatorName.EqualityOperator, "a < b", "a <= b"),
                        MutationVerdict.Error(listOf(Reason.RunUnreadable("expected <hit>")), log = "native/3.log"),
                    ),
                ),
                skippedSources = listOf("../shared/<Linked>.kt"),
            ),
        )

        MutationReport.write(
            output,
            directory,
            targets,
            excludedTests = listOf("*.<Slow>Test", "A.b"),
            excludedOperators = listOf("elvis", "range"),
            excludedCalls = listOf("log.*"),
        )

        val report = File(output, "report.json").readText()
        val expected = Json.parseToJsonElement(
            """
            {
              "schemaVersion": 1,
              "excludedTests": ["*.<Slow>Test", "A.b"],
              "excludedOperators": ["elvis", "range"],
              "excludedCalls": ["log.*"],
              "targets": {
                "jvm": {
                  "baseline": {"status": "PASSED", "log": "jvm/baseline.log"},
                  "mutants": [
                    {"id": 2, "file": "Logic.kt", "line": 2, "column": 15, "endLine": 2, "endColumn": 20,
                     "mutatorName": "EqualityOperator", "original": "e < f", "replacement": "e <= f", "status": "NO_COVERAGE"},
                    {"id": 1, "file": "Logic.kt", "line": 1, "column": 14, "endLine": 1, "endColumn": 19,
                     "mutatorName": "EqualityOperator", "original": "a < b", "replacement": "a <= b", "status": "KILLED", "log": "jvm/1.log",
                     "failedTests": ["Boundary.equal"]}
                  ]
                },
                "native<&>": {
                  "baseline": {"status": "PASSED", "log": "native/baseline.log"},
                  "mutants": [
                    {"id": 3, "file": "Logic.kt", "line": 1, "column": 14, "endLine": 1, "endColumn": 19,
                     "mutatorName": "EqualityOperator", "original": "a < b", "replacement": "a <= b", "status": "ERROR",
                     "reason": "expected <hit>", "log": "native/3.log"}
                  ],
                  "skippedSources": ["../shared/<Linked>.kt"]
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals(expected, Json.parseToJsonElement(report))
        assertTrue(report.endsWith("\n"))

        val html = File(output, "report.html").readText()
        assertTrue(html.contains("<th>Source</th><th>jvm</th><th>native&lt;&amp;&gt;</th>"))
        assertTrue(
            "<p>Excluded tests: *.&lt;Slow&gt;Test, A.b</p><p>Excluded operators: elvis, range</p><p>Excluded calls: log.*</p>" in html,
        )
        assertTrue("<p>native&lt;&amp;&gt; skipped sources outside the module directory: ../shared/&lt;Linked&gt;.kt</p>" in html)
        assertTrue(html.contains("jvm baseline: PASSED · native&lt;&amp;&gt; baseline: PASSED"))
        val firstRow = """<tr><td><small>Logic.kt:1:14</small><code>val less = a &lt; b &amp;&amp; c &gt; d</code>""" +
            """<small>EqualityOperator</small><code>a &lt; b → a &lt;= b</code></td>""" +
            """<td><span class="KILLED">KILLED</span><code>Boundary.equal</code></td>""" +
            """<td><span class="ERROR">ERROR</span><p>expected &lt;hit&gt;</p></td></tr>"""
        val secondRow = """<tr><td><small>Logic.kt:2:15</small><code>val again = e &lt; f</code>""" +
            """<small>EqualityOperator</small><code>e &lt; f → e &lt;= f</code></td>""" +
            """<td><span class="NO_COVERAGE">NO_COVERAGE</span></td><td><span class="ABSENT">ABSENT</span></td></tr>"""
        assertTrue(html.contains("<tbody>$firstRow$secondRow</tbody>"))
    }

    @Test
    fun groupsByPositionRangeOperatorAndReplacementAcrossTargets() {
        File(directory, "Logic.kt").writeText("a ?: b ?: c\n")
        val failedTests = listOf("Boundary.equal")
        fun mutant(
            id: Int, endColumn: Int, mutatorName: MutatorName, original: String, replacement: String,
            verdict: MutationVerdict, endLine: Int = 1,
        ) = MutantResult(id, Mutation("Logic.kt", 1, 1, endLine, endColumn, mutatorName, original, replacement), verdict)
        val targets = linkedMapOf(
            "jvm" to manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, setOf(1, 2, 3, 5)),
                listOf(
                    mutant(
                        1, 12, MutatorName.LogicalOperator, "a ?: b ?: c", "c",
                        MutationVerdict.Killed("jvm/1.log", KillCause.TestFailures(failedTests), testInventoryChanged = false),
                    ),
                    mutant(
                        2, 12, MutatorName.LogicalOperator, "a ?: b ?: c", "b",
                        MutationVerdict.Killed("jvm/2.log", KillCause.TestFailures(failedTests), testInventoryChanged = false),
                    ),
                    mutant(3, 7, MutatorName.LogicalOperator, "a ?: b", "b", MutationVerdict.Survived("jvm/3.log", false)),
                    mutant(5, 7, MutatorName.LogicalOperator, "a ?:\nb", "b", MutationVerdict.Timeout("jvm/5.log", 3), endLine = 2),
                    mutant(4, 7, MutatorName.EqualityOperator, "a ?: b", "b", MutationVerdict.NoCoverage),
                ),
            ),
            "native" to manifestLoaded(
                BaselineResult.Passed("native/baseline.log", tests, emptySet()),
                listOf(mutant(8, 7, MutatorName.LogicalOperator, "a ?: b", "b", MutationVerdict.NoCoverage)),
            ),
        )

        MutationReport.write(directory, directory, targets)

        val html = File(directory, "report.html").readText()
        fun row(
            mutatorName: MutatorName, change: String, status: MutantStatus, details: String = "", nativeStatus: String = "ABSENT",
        ) =
            "<tr><td><small>Logic.kt:1:1</small><code>a ?: b ?: c</code><small>$mutatorName</small><code>$change</code></td>" +
                """<td><span class="$status">$status</span>$details</td>""" +
                """<td><span class="$nativeStatus">$nativeStatus</span></td></tr>"""
        val rows = listOf(
            row(MutatorName.EqualityOperator, "a ?: b → b", MutantStatus.NO_COVERAGE),
            row(MutatorName.LogicalOperator, "a ?: b → b", MutantStatus.SURVIVED, nativeStatus = "NO_COVERAGE"),
            row(MutatorName.LogicalOperator, "a ?: b ?: c → b", MutantStatus.KILLED, "<code>Boundary.equal</code>"),
            row(MutatorName.LogicalOperator, "a ?: b ?: c → c", MutantStatus.KILLED, "<code>Boundary.equal</code>"),
            row(MutatorName.LogicalOperator, "a ?:\nb → b", MutantStatus.TIMEOUT, "<p>Gradle exceeded 3s</p>"),
        )
        assertTrue(html.contains("<tbody>${rows.joinToString("")}</tbody>"))
    }

    @Test
    fun warnsAboutUnreliableResults() {
        val finalBaseline = BaselineResult.Error(Reason.BaselineTestsFailed(listOf("Boundary.equal")), "jvm/final-baseline.log")
        val target = manifestLoaded(BaselineResult.Passed("jvm/baseline.log", tests, setOf(1)), emptyList(), finalBaseline = finalBaseline)

        MutationReport.write(directory, directory, mapOf("jvm" to target))

        assertTrue("<p>jvm did not pass its final run without a mutation (baseline tests failed)" in File(directory, "report.html").readText())
        val report = Json.parseToJsonElement(File(directory, "report.json").readText())
        val expected = Json.parseToJsonElement(
            """
            {"status": "ERROR", "reason": "baseline tests failed", "log": "jvm/final-baseline.log", "failedTests": ["Boundary.equal"]}
            """,
        )
        assertEquals(expected, report.jsonObject.getValue("targets").jsonObject.getValue("jvm").jsonObject["finalBaseline"])
    }

    @Test
    fun displaysSourceUnavailableWhenLocationIsOutsideProject() {
        val projectDir = File(directory, "project").also { it.mkdir() }
        File(directory, "Outside.kt").writeText("external content")
        val targets = mapOf(
            "jvm" to manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, emptySet()),
                listOf(
                    MutantResult(
                        1, Mutation("../Outside.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b"),
                        MutationVerdict.NoCoverage,
                    ),
                ),
            ),
        )

        MutationReport.write(directory, projectDir, targets)

        val html = File(directory, "report.html").readText()
        assertTrue(html.contains("<small>../Outside.kt:1:1</small><code>Source unavailable</code>"))
    }
}
