package com.jsoizo.komutant.report

import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TestTime
import com.jsoizo.komutant.result.mutantsByFile
import com.jsoizo.komutant.result.noCoverageCount
import com.jsoizo.komutant.result.slowestFirst
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object MutationPlan {
    const val LOG_DIRECTORY = "plan"
    private const val FILE_NAME = "plan.json"
    private val json = Json { prettyPrint = true }

    fun delete(output: File) {
        rejectSymbolicLink(output.toPath(), "plan")
        Files.deleteIfExists(output.toPath().resolve(FILE_NAME))
    }

    fun write(output: File, targets: Map<String, TargetPlan>, requestedTargets: List<String>, diff: SourceDiff?) {
        val plan =
            Plan(
                schemaVersion = 1,
                complete = diff?.changedLines?.isEmpty() == true || targets.keys.containsAll(requestedTargets),
                requestedTargets = requestedTargets,
                diff = diff?.toReport(),
                targets = targets.mapValues { (_, target) -> target.toPlan() },
            )
        writeReportFile(output.resolve(FILE_NAME), json.encodeToString(plan) + "\n")
    }

    private fun TargetPlan.toPlan(): PlanTarget =
        when (this) {
            is TargetOutcome.ManifestUnavailable ->
                PlanTarget.ManifestUnavailable(ReportManifestError(summary, cause, "$LOG_DIRECTORY/$log"))
            is TargetPlan.BaselineFailed -> PlanTarget.BaselineFailed(baseline, "$LOG_DIRECTORY/${baseline.log}")
            is TargetPlan.Executable ->
                PlanTarget.BaselinePassed(
                    baseline = baseline,
                    log = "$LOG_DIRECTORY/${baseline.log}",
                    mutantsByFile = mutantsByFile(),
                    noCoverageCount = noCoverageCount,
                    suppressedCount = suppressedCount,
                    testTimes = testTimes.slowestFirst(),
                )
        }
}

@Serializable
internal data class Plan(
    val schemaVersion: Int,
    val complete: Boolean,
    val requestedTargets: List<String>,
    val diff: ReportDiff? = null,
    val targets: Map<String, PlanTarget>,
)

@Serializable(with = PlanTargetSerializer::class)
internal sealed interface PlanTarget {
    @Serializable
    @ConsistentCopyVisibility
    data class BaselinePassed
    private constructor(
        val baseline: ReportBaseline,
        val mutantsByFile: Map<String, Int>,
        val noCoverageCount: Int,
        val suppressedCount: Int = 0,
        val testTimes: List<TestTime>,
    ) : PlanTarget {
        constructor(
            baseline: BaselineResult.Passed,
            log: String,
            mutantsByFile: Map<String, Int>,
            noCoverageCount: Int,
            suppressedCount: Int,
            testTimes: List<TestTime>,
        ) : this(baseline.toReport(log), mutantsByFile, noCoverageCount, suppressedCount, testTimes)
    }

    @Serializable
    @ConsistentCopyVisibility
    data class BaselineFailed private constructor(val baseline: ReportBaseline) : PlanTarget {
        constructor(baseline: BaselineResult.Failed, log: String) : this(baseline.toReport(log))
    }

    @Serializable data class ManifestUnavailable(val manifestError: ReportManifestError) : PlanTarget
}

internal object PlanTargetSerializer : JsonContentPolymorphicSerializer<PlanTarget>(PlanTarget::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<PlanTarget> {
        val target = element as? JsonObject ?: throw SerializationException("Expected a JSON object for plan target")
        val status =
            (target["baseline"] as? JsonObject)?.get("status")?.let {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
            }
        return when {
            "manifestError" in target -> PlanTarget.ManifestUnavailable.serializer()
            status == BaselineStatus.PASSED.name -> PlanTarget.BaselinePassed.serializer()
            else -> PlanTarget.BaselineFailed.serializer()
        }
    }
}
