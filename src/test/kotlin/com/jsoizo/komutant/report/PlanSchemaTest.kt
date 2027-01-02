package com.jsoizo.komutant.report

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.configuration.DiffScope
import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.contract.ManifestEntry
import com.jsoizo.komutant.contract.Mutation
import com.jsoizo.komutant.contract.MutationManifest
import com.jsoizo.komutant.contract.MutatorName
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TestTime
import io.github.optimumcode.json.schema.JsonSchema
import io.github.optimumcode.json.schema.ValidationError
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

class PlanSchemaTest {
    @TempDir lateinit var directory: File

    private val schemaText = File("schemas/plan-v1.schema.json").readText()
    private val schema = JsonSchema.fromDefinition(schemaText)
    private val definitions = schemaDefinitions(schemaText, rootName = "plan")

    private fun errors(plan: JsonElement): List<ValidationError> = buildList { schema.validate(plan, ::add) }

    @Test
    fun writesEveryKindOfTargetResult() {
        val mutation = Mutation("Logic.kt", 1, 1, 1, 6, MutatorName.EqualityOperator, "a < b", "a <= b")
        val manifest =
            MutationManifest(
                listOf(ManifestEntry(1, mutation)),
                skippedSources = emptyList(),
                suppressedMutations = listOf(mutation.copy(line = 3, endLine = 3)),
            )
        val targets =
            mapOf(
                "passed" to
                    TargetPlan.Executable(
                        manifest,
                        BaselineResult.Passed(
                            "passed/baseline.log",
                            emptyMap(),
                            setOf(1),
                            listOf(TestTime("LogicTest.boundary", 42)),
                        ),
                        Duration.ZERO,
                        changedLines = null,
                    ),
                "failed" to
                    TargetPlan.BaselineFailed(
                        manifest,
                        BaselineResult.Error(Reason.NoExecutedTests, "failed/baseline.log"),
                        changedLines = null,
                    ),
                "timedOut" to
                    TargetPlan.BaselineFailed(
                        manifest,
                        BaselineResult.Timeout("timedOut/baseline.log", 900),
                        changedLines = null,
                    ),
                "unavailable" to
                    TargetOutcome.ManifestUnavailable("No manifest.", "Gradle exited with 1", "unavailable/build.log"),
            )

        MutationPlan.write(
            directory,
            targets,
            targets.keys.toList(),
            diff = SourceDiff("main", "1a2b3c", DiffScope.LINE, ChangedLines(mapOf("Logic.kt" to listOf(1..1)))),
        )

        val plan = Json.parseToJsonElement(directory.resolve("plan.json").readText())
        val expected =
            Json.parseToJsonElement(
                """
            {
              "schemaVersion": 1,
              "complete": true,
              "requestedTargets": ["passed", "failed", "timedOut", "unavailable"],
              "diff": {"base": "main", "mergeBase": "1a2b3c", "scope": "line"},
              "targets": {
                "passed": {
                  "baseline": {"status": "PASSED", "log": "plan/passed/baseline.log"},
                  "mutantsByFile": {"Logic.kt": 1},
                  "noCoverageCount": 0,
                  "suppressedCount": 1,
                  "testTimes": [{"test": "LogicTest.boundary", "milliseconds": 42}]
                },
                "failed": {
                  "baseline": {
                    "status": "ERROR",
                    "reason": "test result XML is missing or has no executed tests",
                    "log": "plan/failed/baseline.log"
                  }
                },
                "timedOut": {
                  "baseline": {
                    "status": "TIMEOUT",
                    "reason": "Gradle exceeded 900s; if the tests need more time, increase baselineTimeoutSeconds",
                    "log": "plan/timedOut/baseline.log"
                  }
                },
                "unavailable": {
                  "manifestError": {
                    "summary": "No manifest.", "cause": "Gradle exited with 1", "log": "plan/unavailable/build.log"
                  }
                }
              }
            }
            """,
            )
        assertEquals(expected, plan)
        assertEquals(emptyList(), errors(plan))
        assertEquals(plan, Json.parseToJsonElement(Json.encodeToString(Json.decodeFromString<Plan>(plan.toString()))))
    }

    @Test
    fun describesEveryFieldOfThePlan() {
        val passed = PlanTarget.BaselinePassed.serializer().descriptor
        val written =
            mapOf(
                "plan" to Plan.serializer().descriptor.writtenFields(),
                "diff" to ReportDiff.serializer().descriptor.writtenFields(),
                "target" to
                    writtenFields(
                        passed,
                        PlanTarget.BaselineFailed.serializer().descriptor,
                        PlanTarget.ManifestUnavailable.serializer().descriptor,
                    ),
                "baseline" to ReportBaseline.serializer().descriptor.writtenFields(),
                "manifestError" to ReportManifestError.serializer().descriptor.writtenFields(),
                "testTime" to TestTime.serializer().descriptor.writtenFields(),
            )
        val diff = definitions.getValue("plan").getValue("properties").jsonObject.getValue("diff").jsonObject

        assertEquals(written, describedFields(definitions + ("diff" to diff)))
        val requiredAfterPassingBaseline =
            definitions.getValue("target").getValue("then").jsonObject.strings("required")
        assertEquals(
            passed.writtenFields().filterValues { it.required }.keys,
            requiredAfterPassingBaseline + "baseline",
        )
    }

    @Test
    fun listsEveryBaselineStatus() {
        val status = definitions.getValue("baseline").getValue("properties").jsonObject.getValue("status").jsonObject

        assertEquals(BaselineStatus.entries.map { it.name }.toSet(), status.strings("enum"))
    }

    @Test
    fun rejectsPassingBaselineWithoutCountsOrTimings() {
        val plan =
            Json.parseToJsonElement(
                """
            {
              "schemaVersion": 1,
              "complete": true,
              "requestedTargets": ["jvm"],
              "targets": {"jvm": {"baseline": {"status": "PASSED", "log": "plan/jvm/baseline.log"}}}
            }
            """,
            )

        assertTrue(errors(plan).isNotEmpty())
        assertFailsWith<SerializationException> { Json.decodeFromString<Plan>(plan.toString()) }
    }

    @Test
    fun rejectsNonObjectPlanTargetsDuringDeserialization() {
        val plan =
            """{"schemaVersion": 1, "complete": true, "requestedTargets": ["jvm"], "targets": {"jvm": "invalid"}}"""

        assertFailsWith<SerializationException> { Json.decodeFromString<Plan>(plan) }
    }
}
