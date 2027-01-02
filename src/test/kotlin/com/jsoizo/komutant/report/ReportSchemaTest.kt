package com.jsoizo.komutant.report

import com.jsoizo.komutant.MutationOperator
import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.configuration.DiffScope
import com.jsoizo.komutant.configuration.MutationFilters
import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.contract.Mutation
import com.jsoizo.komutant.contract.MutatorName
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.KillCause
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.MutantResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetResult
import io.github.optimumcode.json.schema.JsonSchema
import io.github.optimumcode.json.schema.ValidationError
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

class ReportSchemaTest {
    @TempDir lateinit var directory: File

    private val schemaText = File("schemas/report-v1.schema.json").readText()
    private val schema = JsonSchema.fromDefinition(schemaText)
    private val definitions = schemaDefinitions(schemaText, rootName = "report")

    private fun errors(report: JsonElement): List<ValidationError> = buildList { schema.validate(report, ::add) }

    private fun errors(target: String): List<ValidationError> =
        errors(
            Json.parseToJsonElement(
                """{"schemaVersion": 1, "complete": true, "requestedTargets": ["jvm"], "targets": {"jvm": $target}}""",
            ),
        )

    @Test
    fun acceptsReportsWithEveryKindOfResult() {
        val log = "jvm/run.log"
        val failures = KillCause.TestFailures("Boundary.equal")
        val outcomes =
            listOf(
                MutantOutcome.NotReached,
                MutantOutcome.Survived(log, testInventoryChanged = true),
                MutantOutcome.Killed(log, failures, testInventoryChanged = false),
                MutantOutcome.Killed(log, KillCause.TestTaskFailure, testInventoryChanged = false),
                MutantOutcome.Timeout(log, 3),
                MutantOutcome.Error(Reason.BaselineDidNotPass),
                MutantOutcome.Error(Reason.NoExecutedTests, log = log, testFailures = failures),
            )
        val mutants = outcomes.mapIndexed { index, outcome ->
            MutantResult(
                index + 1,
                Mutation("Logic.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b"),
                outcome,
            )
        }
        val baselines =
            listOf(
                BaselineResult.Passed(log, emptyMap(), emptySet()),
                BaselineResult.Timeout(log, 900),
                BaselineResult.Error(Reason.BaselineTestsFailed(failures), log),
            )
        val targets =
            baselines.withIndex().associate { (index, baseline) ->
                "target$index" to
                    TargetResult.ManifestLoaded(baseline, mutants, listOf("../Shared.kt"), emptyList(), 2, baseline)
            } + ("unavailable" to TargetOutcome.ManifestUnavailable("No manifest.", "Gradle exited with 1", log))

        MutationReport.write(
            directory,
            directory,
            targets,
            requestedTargets = targets.keys.toList(),
            filters =
                MutationFilters(
                    excludedTests = listOf("*.SlowTest"),
                    includedOperators = listOf(MutationOperator.BOUNDARY),
                    excludedOperators = listOf(MutationOperator.ELVIS),
                    excludedCalls = listOf("log.*"),
                    includedFiles = listOf("a/"),
                    excludedFiles = listOf("b/"),
                ),
            diff = SourceDiff("main", "1a2b3c", DiffScope.LINE, ChangedLines(mapOf("Logic.kt" to listOf(1..1)))),
        )

        val reportText = File(directory, "report.json").readText()
        val report = Json.parseToJsonElement(reportText)
        assertEquals(emptyList(), errors(report))
        assertEquals(report, Json.parseToJsonElement(Json.encodeToString(Json.decodeFromString<Report>(reportText))))
    }

    @Test
    fun describesEveryFieldOfTheReport() {
        val written =
            mapOf(
                "report" to Report.serializer().descriptor.writtenFields(),
                "diff" to ReportDiff.serializer().descriptor.writtenFields(),
                "target" to
                    writtenFields(
                        ReportTarget.ManifestLoaded.serializer().descriptor,
                        ReportTarget.ManifestUnavailable.serializer().descriptor,
                    ),
                "baseline" to ReportBaseline.serializer().descriptor.writtenFields(),
                "manifestError" to ReportManifestError.serializer().descriptor.writtenFields(),
                "mutant" to ReportMutant.serializer().descriptor.writtenFields(),
            )

        assertEquals(written, describedFields(definitions))
    }

    @Test
    fun listsEveryStatus() {
        fun statuses(definition: String) =
            definitions
                .getValue(definition)
                .getValue("properties")
                .jsonObject
                .getValue("status")
                .jsonObject
                .strings("enum")

        assertEquals(BaselineStatus.entries.map { it.name }.toSet(), statuses("baseline"))
        assertEquals(MutantStatus.entries.map { it.name }.toSet(), statuses("mutant"))
    }

    @Test
    fun requiresEitherABaselineOrAManifestError() {
        val baseline = """"baseline": {"status": "PASSED", "log": "jvm/baseline.log"}"""
        val manifestError =
            """"manifestError": {"summary": "No manifest.", "cause": "Gradle exited with 1", "log": "jvm/build.log"}"""

        assertEquals(emptyList(), errors("""{"mutants": [], $baseline}"""))
        assertEquals(emptyList(), errors("""{"mutants": [], $manifestError}"""))
        assertTrue(errors("""{"mutants": []}""").isNotEmpty())
        assertTrue(errors("""{"mutants": [], $baseline, $manifestError}""").isNotEmpty())
    }

    @Test
    fun acceptsFieldsAndMutatorNamesOfLaterReleases() {
        fun report(status: String) =
            Json.parseToJsonElement(
                """
            {
              "schemaVersion": 1,
              "complete": true,
              "requestedTargets": ["jvm", "native"],
              "diff": {"base": "main", "mergeBase": "1a2b3c", "newField": 1},
              "targets": {
                "jvm": {
                  "baseline": {"status": "PASSED", "log": "jvm/baseline.log", "newField": 1},
                  "mutants": [
                    {"id": 1, "file": "Logic.kt", "line": 1, "column": 1, "endLine": 1, "endColumn": 6, "mutatorName": "NewOperator",
                     "original": "a", "replacement": "b", "status": "$status", "newField": 1}
                  ],
                  "newField": 1
                },
                "native": {
                  "mutants": [],
                  "manifestError": {"summary": "No manifest.", "cause": "Gradle exited with 1", "log": "native/build.log", "newField": 1}
                }
              },
              "newField": 1
            }
            """,
            )

        assertEquals(emptyList(), errors(report("NO_COVERAGE")))
        assertTrue(errors(report("NEW_STATUS")).isNotEmpty())
    }

    @Test
    fun rejectsNonObjectReportTargetsDuringDeserialization() {
        val report =
            """{"schemaVersion": 1, "complete": true, "requestedTargets": ["jvm"], "targets": {"jvm": "invalid"}}"""

        assertFailsWith<SerializationException> { Json.decodeFromString<Report>(report) }
    }
}
