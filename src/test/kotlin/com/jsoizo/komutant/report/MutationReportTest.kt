package com.jsoizo.komutant.report

import com.jsoizo.komutant.MutationOperator
import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.configuration.DiffScope
import com.jsoizo.komutant.configuration.MutationFilters
import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.contract.ManifestEntry
import com.jsoizo.komutant.contract.Mutation
import com.jsoizo.komutant.contract.MutationManifest
import com.jsoizo.komutant.contract.MutatorName
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.KillCause
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.MutantResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.result.TestCase
import com.jsoizo.komutant.result.TestTime
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

class MutationReportTest {
    @TempDir lateinit var directory: File

    private val logicChanges = ChangedLines(mapOf("Logic.kt" to listOf(1..1)))

    private val tests = mapOf(TestCase("Boundary", "equal", skipped = false) to 1)

    private fun manifestLoaded(
        baseline: BaselineResult,
        mutants: List<MutantResult>,
        skippedSources: List<String> = emptyList(),
        unmatchedIncludes: List<String> = emptyList(),
        suppressedCount: Int = 0,
        finalBaseline: BaselineResult? = null,
    ) =
        TargetResult.ManifestLoaded(
            baseline,
            mutants,
            skippedSources,
            unmatchedIncludes,
            suppressedCount,
            finalBaseline,
        )

    @Test
    fun writesReportWithOptionalJsonFieldsAndRowsGroupedByMutation() {
        val source = File(directory, "Logic.kt")
        source.writeText("  val less = a < b && c > d  \nval again = e < f\n")
        val output = File(directory, "reports")
        val targets =
            linkedMapOf(
                "jvm" to
                    manifestLoaded(
                        BaselineResult.Passed("jvm/baseline.log", tests, setOf(1)),
                        listOf(
                            MutantResult(
                                2,
                                Mutation(source.name, 2, 15, 3, 20, MutatorName.EqualityOperator, "e < f", "e <= f"),
                                MutantOutcome.NotReached,
                            ),
                            MutantResult(
                                1,
                                Mutation(source.name, 1, 14, 1, 19, MutatorName.EqualityOperator, "a < b", "a <= b"),
                                MutantOutcome.Killed("jvm/1.log", KillCause.TestFailures("Boundary.equal"), false),
                            ),
                        ),
                    ),
                "native<&>" to
                    manifestLoaded(
                        BaselineResult.Passed("native/baseline.log", tests, setOf(3)),
                        listOf(
                            MutantResult(
                                3,
                                Mutation(source.name, 1, 14, 1, 19, MutatorName.EqualityOperator, "a < b", "a <= b"),
                                MutantOutcome.Error(Reason.RunUnreadable("expected <hit>"), log = "native/3.log"),
                            ),
                        ),
                        skippedSources = listOf("../shared/<Linked>.kt"),
                    ),
            )

        MutationReport.write(
            output,
            directory,
            targets,
            requestedTargets = targets.keys.toList(),
            filters =
                MutationFilters(
                    excludedTests = listOf("*.<Slow>Test", "A.b"),
                    includedOperators = listOf(MutationOperator.BOUNDARY, MutationOperator.ELVIS),
                    excludedOperators = listOf(MutationOperator.ELVIS, MutationOperator.RANGE),
                    excludedCalls = listOf("log.*"),
                    includedFiles = listOf("**/<domain>/**", "a/"),
                    excludedFiles = listOf("**/generated/**"),
                ),
            diff = SourceDiff("origin/<main>", "1a2b3c", DiffScope.FILE, logicChanges),
        )

        val report = File(output, "report.json").readText()
        val expected =
            Json.parseToJsonElement(
                """
                {
                  "schemaVersion": 1,
                  "complete": true,
                  "requestedTargets": ["jvm", "native<&>"],
                  "excludedTests": ["*.<Slow>Test", "A.b"],
                  "includedOperators": ["boundary", "elvis"],
                  "excludedOperators": ["elvis", "range"],
                  "excludedCalls": ["log.*"],
                  "includedFiles": ["**/<domain>/**", "a/"],
                  "excludedFiles": ["**/generated/**"],
                  "diff": {"base": "origin/<main>", "mergeBase": "1a2b3c", "scope": "file"},
                  "targets": {
                    "jvm": {
                      "baseline": {"status": "PASSED", "log": "jvm/baseline.log"},
                      "mutants": [
                        {"id": 2, "file": "Logic.kt", "line": 2, "column": 15, "endLine": 3, "endColumn": 20,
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
                """
                    .trimIndent(),
            )
        assertEquals(expected, Json.parseToJsonElement(report))
        assertTrue(report.endsWith("\n"))

        val html = File(output, "report.html").readText()
        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue("""<meta charset="utf-8">""" in html)
        assertTrue(html.contains("<th>Source</th><th>jvm</th><th>native&lt;&amp;&gt;</th>"))
        assertTrue(
            "<p>Included files: **/&lt;domain&gt;/**, a/</p><p>Excluded files: **/generated/**</p>" +
                "<p>Excluded tests: *.&lt;Slow&gt;Test, A.b</p><p>Included mutation operators: boundary, elvis</p>" +
                "<p>Excluded mutation operators: elvis, range</p><p>Excluded calls: log.*</p>" +
                "<p>Selected only the mutants in Kotlin source files added or modified since 1a2b3c, " +
                "the merge base with origin/&lt;main&gt;.</p>" in html,
        )
        assertTrue(
            "<p>native&lt;&amp;&gt; skipped sources outside the module directory: ../shared/&lt;Linked&gt;.kt</p>" in
                html,
        )
        assertTrue(html.contains("jvm baseline: PASSED · native&lt;&amp;&gt; baseline: PASSED"))
        val firstRow =
            """<tr><td><small>Logic.kt:1:14</small><code>val less = a &lt; b &amp;&amp; c &gt; d</code>""" +
                """<small>EqualityOperator</small><code>a &lt; b → a &lt;= b</code></td>""" +
                """<td><span class="KILLED">KILLED</span><code>Boundary.equal</code></td>""" +
                """<td><span class="ERROR">ERROR</span><p>expected &lt;hit&gt;</p></td></tr>"""
        val secondRow =
            """<tr><td><small>Logic.kt:2:15</small><code>val again = e &lt; f</code>""" +
                """<small>EqualityOperator</small><code>e &lt; f → e &lt;= f</code></td>""" +
                """<td><span class="NO_COVERAGE">NO_COVERAGE</span></td><td><span class="ABSENT">ABSENT</span></td></tr>"""
        assertTrue(html.contains("<tbody>$firstRow$secondRow</tbody>"))
    }

    @Test
    fun groupsByPositionRangeOperatorAndReplacementAcrossTargets() {
        File(directory, "Logic.kt").writeText("a ?: b ?: c\n")
        val failures = KillCause.TestFailures("Boundary.equal")
        fun mutant(
            id: Int,
            endColumn: Int,
            mutatorName: MutatorName,
            original: String,
            replacement: String,
            outcome: MutantOutcome,
            endLine: Int = 1,
        ) =
            MutantResult(
                id,
                Mutation("Logic.kt", 1, 1, endLine, endColumn, mutatorName, original, replacement),
                outcome,
            )
        val targets =
            linkedMapOf(
                "jvm" to
                    manifestLoaded(
                        BaselineResult.Passed("jvm/baseline.log", tests, setOf(1, 2, 3, 5)),
                        listOf(
                            mutant(
                                1,
                                12,
                                MutatorName.LogicalOperator,
                                "a ?: b ?: c",
                                "c",
                                MutantOutcome.Killed("jvm/1.log", failures, testInventoryChanged = false),
                            ),
                            mutant(
                                2,
                                12,
                                MutatorName.LogicalOperator,
                                "a ?: b ?: c",
                                "b",
                                MutantOutcome.Killed("jvm/2.log", failures, testInventoryChanged = false),
                            ),
                            mutant(
                                3,
                                7,
                                MutatorName.LogicalOperator,
                                "a ?: b",
                                "b",
                                MutantOutcome.Survived("jvm/3.log", false),
                            ),
                            mutant(
                                5,
                                7,
                                MutatorName.LogicalOperator,
                                "a ?:\nb",
                                "b",
                                MutantOutcome.Timeout("jvm/5.log", 3),
                                endLine = 2,
                            ),
                            mutant(4, 7, MutatorName.EqualityOperator, "a ?: b", "b", MutantOutcome.NotReached),
                        ),
                    ),
                "native" to
                    manifestLoaded(
                        BaselineResult.Passed("native/baseline.log", tests, emptySet()),
                        listOf(mutant(8, 7, MutatorName.LogicalOperator, "a ?: b", "b", MutantOutcome.NotReached)),
                    ),
            )

        MutationReport.write(directory, directory, targets, targets.keys.toList())

        val html = File(directory, "report.html").readText()
        fun row(
            mutatorName: MutatorName,
            change: String,
            status: MutantStatus,
            details: String = "",
            nativeStatus: String = "ABSENT",
        ) =
            "<tr><td><small>Logic.kt:1:1</small><code>a ?: b ?: c</code><small>$mutatorName</small><code>$change</code></td>" +
                """<td><span class="$status">$status</span>$details</td>""" +
                """<td><span class="$nativeStatus">$nativeStatus</span></td></tr>"""
        val rows =
            listOf(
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
        val finalBaseline =
            BaselineResult.Error(
                Reason.BaselineTestsFailed(KillCause.TestFailures("Boundary.equal")),
                "jvm/final-baseline.log",
            )
        val target =
            manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, setOf(1)),
                emptyList(),
                finalBaseline = finalBaseline,
            )

        MutationReport.write(directory, directory, mapOf("jvm" to target), listOf("jvm"))

        assertTrue(
            "<p>jvm did not pass its final run without a mutation (baseline tests failed)" in
                File(directory, "report.html").readText(),
        )
        val report = Json.parseToJsonElement(File(directory, "report.json").readText())
        val expected =
            Json.parseToJsonElement(
                """
            {"status": "ERROR", "reason": "baseline tests failed", "log": "jvm/final-baseline.log", "failedTests": ["Boundary.equal"]}
            """,
            )
        assertEquals(
            expected,
            report.jsonObject.getValue("targets").jsonObject.getValue("jvm").jsonObject["finalBaseline"],
        )
    }

    @Test
    fun namesTheSettingIfTheFinalBaselineTimesOut() {
        val target =
            manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, setOf(1)),
                emptyList(),
                finalBaseline = BaselineResult.Timeout("jvm/final-baseline.log", 3),
            )

        val reason = "Gradle exceeded 3s; if the tests need more time, increase baselineTimeoutSeconds"
        val report = assertIs<ReportTarget.ManifestLoaded>(target.toReport())
        assertEquals(ReportBaseline(BaselineStatus.TIMEOUT, reason, "jvm/final-baseline.log"), report.finalBaseline)
        assertTrue("without a mutation ($reason), so" in target.warnings("jvm").single())
        assertTrue(target.failed)
    }

    @Test
    fun distinguishesAnUnavailableManifestFromAnEmptyOne() {
        val baseline = BaselineResult.Passed("baseline.log", tests, emptySet())
        val mutant =
            MutantResult(
                1,
                Mutation("Logic.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b"),
                MutantOutcome.NotReached,
            )
        val targets =
            mapOf(
                "jvm" to manifestLoaded(baseline, listOf(mutant)),
                "unavailable" to
                    TargetOutcome.ManifestUnavailable("No manifest.", "Gradle exited with 1", "unavailable/build.log"),
                "empty" to manifestLoaded(baseline, emptyList()),
            )

        MutationReport.write(directory, directory, targets, targets.keys.toList())

        assertTrue(
            """<td><span class="ERROR">ERROR</span><p>No manifest.</p></td><td><span class="ABSENT">ABSENT</span></td></tr>""" in
                File(directory, "report.html").readText(),
        )
        val report = Json.parseToJsonElement(File(directory, "report.json").readText()).jsonObject
        assertEquals(Json.parseToJsonElement("true"), report["complete"])
        val targetReports = report.getValue("targets").jsonObject
        assertEquals(
            Json.parseToJsonElement(
                """
                {"mutants": [], "manifestError": {"summary": "No manifest.", "cause": "Gradle exited with 1", "log": "unavailable/build.log"}}
                """,
            ),
            targetReports["unavailable"],
        )
        assertEquals(listOf("mutants", "manifestError"), targetReports.getValue("unavailable").jsonObject.keys.toList())
        assertEquals(listOf("baseline", "mutants"), targetReports.getValue("empty").jsonObject.keys.toList())
    }

    @Test
    fun warnsAboutIncludesThatNoTargetMatched() {
        fun warnings(vararg targets: TargetResult): List<String> {
            val results = targets.withIndex().associate { (index, target) -> "target$index" to target }
            MutationReport.write(directory, directory, results, results.keys.toList())
            val html = File(directory, "report.html").readText()
            return Regex("<p>No source file matches these include patterns: (.*?)</p>")
                .findAll(html)
                .map { it.groupValues[1] }
                .toList()
        }
        fun unmatched(vararg includes: String) =
            manifestLoaded(
                BaselineResult.Passed("baseline.log", tests, emptySet()),
                emptyList(),
                unmatchedIncludes = includes.toList(),
            )
        val unavailable = TargetOutcome.ManifestUnavailable("No manifest.", "Gradle exited with 1", "build.log")

        assertEquals(listOf("**/a/**, **/b/**"), warnings(unmatched("**/a/**", "**/b/**")))
        assertEquals(listOf("**/b/**"), warnings(unmatched("**/a/**", "**/b/**"), unmatched("**/b/**")))
        assertEquals(emptyList(), warnings(unmatched("**/a/**"), unmatched()))
        assertEquals(emptyList(), warnings(unmatched("**/a/**"), unavailable))
    }

    @Test
    fun explainsWhyADiffSelectedNoMutation() {
        val noMutants = manifestLoaded(BaselineResult.Passed("baseline.log", tests, emptySet()), emptyList())
        val mutant =
            MutantResult(
                1,
                Mutation("Logic.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b"),
                MutantOutcome.NotReached,
            )
        val unavailable = TargetOutcome.ManifestUnavailable("No manifest.", "Gradle exited with 1", "build.log")
        fun summary(scope: DiffScope, changedLines: ChangedLines, vararg targets: TargetResult): String =
            SourceDiff("main", "1a2b3c", scope, changedLines).summary(targets.toList())
        val range = "since 1a2b3c, the merge base with main"

        assertEquals(
            "No mutants were selected because no Kotlin source file of this module was added or modified $range.",
            summary(DiffScope.FILE, ChangedLines(emptyMap())),
        )
        assertEquals(
            "No mutants were selected because no line in a Kotlin source file of this module was changed $range.",
            summary(DiffScope.LINE, ChangedLines(emptyMap())),
        )
        for ((scope, preposition, sources) in
            listOf(
                Triple(DiffScope.FILE, "in", "Kotlin source files added or modified"),
                Triple(DiffScope.LINE, "on", "Kotlin source lines changed"),
            )) {
            assertEquals(
                "No mutants were selected because the $sources $range have no mutants to run.",
                summary(scope, logicChanges, noMutants, noMutants),
            )
            val selected = "Selected only the mutants $preposition $sources $range."
            assertEquals(
                selected,
                summary(scope, logicChanges, noMutants, noMutants.copy(mutants = listOf(mutant))),
            )
            assertEquals(selected, summary(scope, logicChanges, noMutants, unavailable))
        }
    }

    @Test
    fun distinguishesAnInterruptedRunFromACompletedJvmOnlyRun() {
        val target =
            manifestLoaded(
                BaselineResult.Passed("jvm/baseline.log", tests, emptySet()),
                emptyList(),
                unmatchedIncludes = listOf("**/Native.kt"),
            )
        val targets = mapOf("jvm" to target)
        val filters = MutationFilters(includedFiles = listOf("**/Native.kt"))

        MutationReport.write(directory, directory, targets, listOf("jvm", "macosArm64"), filters)

        val partial = Json.parseToJsonElement(File(directory, "report.json").readText()).jsonObject
        val partialHtml = File(directory, "report.html").readText()

        MutationReport.write(directory, directory, targets, listOf("jvm"), filters)

        val completed = Json.parseToJsonElement(File(directory, "report.json").readText()).jsonObject
        val completedHtml = File(directory, "report.html").readText()

        assertEquals(completed.getValue("targets"), partial.getValue("targets"))
        assertEquals(Json.parseToJsonElement("false"), partial["complete"])
        assertEquals(Json.parseToJsonElement("""["jvm", "macosArm64"]"""), partial["requestedTargets"])
        assertEquals(Json.parseToJsonElement("true"), completed["complete"])
        assertEquals(Json.parseToJsonElement("""["jvm"]"""), completed["requestedTargets"])
        assertTrue("Incomplete run. Missing results for macosArm64." in partialHtml)
        assertFalse("Incomplete run" in completedHtml)
        assertFalse("No source file matches" in partialHtml)
        assertTrue("No source file matches these include patterns: **/Native.kt" in completedHtml)
    }

    @Test
    fun doesNotSayThatNothingWasSelectedBeforeEveryTargetFinished() {
        val noMutants = manifestLoaded(BaselineResult.Passed("baseline.log", tests, emptySet()), emptyList())
        fun saysNothingWasSelected(requestedTargets: List<String>): Boolean {
            val diff = SourceDiff("main", "1a2b3c", DiffScope.LINE, logicChanges)
            MutationReport.write(directory, directory, mapOf("jvm" to noMutants), requestedTargets, diff = diff)
            return "No mutants were selected" in File(directory, "report.html").readText()
        }

        assertFalse(saysNothingWasSelected(listOf("jvm", "macosArm64")))
        assertTrue(saysNothingWasSelected(listOf("jvm")))
    }

    @Test
    fun writesAReportWithoutTargetsIfNoFileChanged() {
        val diff = SourceDiff("main", "1a2b3c", DiffScope.LINE, ChangedLines(emptyMap()))

        MutationReport.write(directory, directory, emptyMap(), listOf("jvm", "macosArm64"), diff = diff)

        assertEquals(
            Json.parseToJsonElement(
                """
                {
                  "schemaVersion": 1, "complete": true, "requestedTargets": ["jvm", "macosArm64"],
                  "diff": {"base": "main", "mergeBase": "1a2b3c", "scope": "line"}, "targets": {}
                }
                """,
            ),
            Json.parseToJsonElement(File(directory, "report.json").readText()),
        )
        val html = File(directory, "report.html").readText()
        assertTrue("<p>${diff.summary(emptyList())}</p>" in html)
        assertFalse("Incomplete run" in html)
    }

    @Test
    fun printsTheNumberOfSuppressedMutants() {
        val baseline = BaselineResult.Passed("jvm/baseline.log", tests, emptySet())
        fun lines(suppressedCount: Int) =
            manifestLoaded(baseline, emptyList(), suppressedCount = suppressedCount).consoleLines("jvm", directory)

        assertEquals(listOf("jvm baseline: PASSED"), lines(0))
        assertEquals(listOf("jvm baseline: PASSED", "jvm: 1 mutant suppressed by comments"), lines(1))
        assertEquals(listOf("jvm baseline: PASSED", "jvm: 2 mutants suppressed by comments"), lines(2))
    }

    @Test
    fun describesAPlanByFile() {
        fun mutations(file: String, count: Int) =
            List(count) { Mutation(file, it + 1, 1, it + 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b") }
        fun plan(
            covered: List<Mutation>,
            uncovered: List<Mutation> = emptyList(),
            suppressed: List<Mutation> = emptyList(),
            testTimes: List<TestTime> = emptyList(),
        ): List<String> {
            val baseline =
                BaselineResult.Passed("baseline.log", tests, covered.indices.map { it + 1 }.toSet(), testTimes)
            val entries = (covered + uncovered).mapIndexed { index, mutation -> ManifestEntry(index + 1, mutation) }
            return TargetPlan.Executable(
                    MutationManifest(entries, skippedSources = emptyList(), suppressedMutations = suppressed),
                    baseline,
                    Duration.ZERO,
                    changedLines = null,
                )
                .describe("jvm")
        }
        val unavailable = "jvm: test times are not available"

        assertEquals(
            listOf(
                "jvm: 125 mutants to run, 3 not reached by the baseline",
                "  115 (92%)  Price.kt",
                "    5  (4%)  Audit.kt",
                "    5  (4%)  Order.kt",
                unavailable,
            ),
            plan(
                mutations("Order.kt", 5) + mutations("Price.kt", 115) + mutations("Audit.kt", 5),
                uncovered = mutations("Order.kt", 1) + mutations("Unused.kt", 2),
            ),
        )
        assertEquals(
            listOf(
                "jvm: 1 mutant to run, 0 not reached by the baseline",
                "  1 (100%)  Price.kt",
                "jvm: 2 mutants suppressed by comments",
                unavailable,
            ),
            plan(mutations("Price.kt", 1), suppressed = mutations("Price.kt", 2)),
        )
        assertEquals(
            listOf("jvm: 0 mutants to run, 2 not reached by the baseline", unavailable),
            plan(emptyList(), uncovered = mutations("Unused.kt", 2)),
        )
        assertEquals(
            listOf(
                "jvm: 0 mutants to run, 0 not reached by the baseline",
                "jvm: slowest tests in the baseline",
                "  12.345s  Boundary.slowest",
                "   0.050s  Boundary.a",
                "   0.050s  Boundary.b",
            ) + (8 downTo 2).map { "   0.00${it}s  Boundary.fast$it" },
            plan(
                emptyList(),
                testTimes =
                    (1L..8L).map { TestTime("Boundary.fast$it", it) } +
                        listOf(
                            TestTime("Boundary.b", 50),
                            TestTime("Boundary.slowest", 12_345),
                            TestTime("Boundary.a", 50),
                        ),
            ),
        )
    }

    @Test
    fun displaysSourceUnavailableWhenLocationIsOutsideProject() {
        val projectDir = File(directory, "project").also { it.mkdir() }
        File(directory, "Outside.kt").writeText("external content")
        val targets =
            mapOf(
                "jvm" to
                    manifestLoaded(
                        BaselineResult.Passed("jvm/baseline.log", tests, emptySet()),
                        listOf(
                            MutantResult(
                                1,
                                Mutation("../Outside.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b"),
                                MutantOutcome.NotReached,
                            ),
                        ),
                    ),
            )

        MutationReport.write(directory, projectDir, targets, targets.keys.toList())

        val html = File(directory, "report.html").readText()
        assertTrue(html.contains("<small>../Outside.kt:1:1</small><code>Source unavailable</code>"))
    }
}
