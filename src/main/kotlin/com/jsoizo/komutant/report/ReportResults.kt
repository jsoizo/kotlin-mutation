package com.jsoizo.komutant.report

import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.contract.MutatorName
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.MutantResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.result.describe
import com.jsoizo.komutant.result.failedTests
import com.jsoizo.komutant.result.reasonText
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

internal enum class BaselineStatus {
    PASSED,
    ERROR,
    TIMEOUT,
}

internal enum class MutantStatus {
    KILLED,
    SURVIVED,
    NO_COVERAGE,
    ERROR,
    TIMEOUT,
}

@Serializable
internal data class Report(
    val schemaVersion: Int,
    val complete: Boolean,
    val requestedTargets: List<String>,
    val excludedTests: List<String> = emptyList(),
    val includedOperators: List<String> = emptyList(),
    val excludedOperators: List<String> = emptyList(),
    val excludedCalls: List<String> = emptyList(),
    val includedFiles: List<String> = emptyList(),
    val excludedFiles: List<String> = emptyList(),
    val diff: ReportDiff? = null,
    val targets: Map<String, ReportTarget>,
)

@Serializable internal data class ReportDiff(val base: String, val mergeBase: String, val scope: String? = null)

@Serializable(with = ReportTargetSerializer::class)
internal sealed interface ReportTarget {
    val mutants: List<ReportMutant>

    @Serializable
    data class ManifestLoaded(
        val baseline: ReportBaseline,
        override val mutants: List<ReportMutant>,
        val finalBaseline: ReportBaseline? = null,
        val skippedSources: List<String> = emptyList(),
        val suppressedCount: Int = 0,
    ) : ReportTarget

    @Serializable
    @ConsistentCopyVisibility
    data class ManifestUnavailable
    private constructor(
        override val mutants: List<ReportMutant>,
        val manifestError: ReportManifestError,
    ) : ReportTarget {
        constructor(manifestError: ReportManifestError) : this(emptyList(), manifestError)
    }
}

// ClassDiscriminatorMode would also omit the discriminator, but a root project can bring a kotlinx-serialization that
// lacks it
internal object ReportTargetSerializer : JsonContentPolymorphicSerializer<ReportTarget>(ReportTarget::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<ReportTarget> {
        val target = element as? JsonObject ?: throw SerializationException("Expected a JSON object for report target")
        return if ("manifestError" in target) {
            ReportTarget.ManifestUnavailable.serializer()
        } else {
            ReportTarget.ManifestLoaded.serializer()
        }
    }
}

@Serializable internal data class ReportManifestError(val summary: String, val cause: String, val log: String)

@Serializable
internal data class ReportBaseline(
    val status: BaselineStatus,
    val reason: String? = null,
    val log: String,
    val failedTests: List<String>? = null,
)

@Serializable
internal data class ReportMutant(
    val id: Int,
    val file: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val mutatorName: MutatorName,
    val original: String,
    val replacement: String,
    val status: MutantStatus,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)

internal fun SourceDiff.toReport(): ReportDiff = ReportDiff(base, mergeBase, scope.id)

internal fun TargetResult.toReport(): ReportTarget =
    when (this) {
        is TargetOutcome.ManifestUnavailable ->
            ReportTarget.ManifestUnavailable(ReportManifestError(summary, cause, log))
        is TargetResult.ManifestLoaded ->
            ReportTarget.ManifestLoaded(
                baseline = baseline.toReport(),
                mutants = mutants.map { it.toReport() },
                finalBaseline = finalBaseline?.toReport(),
                skippedSources = skippedSources,
                suppressedCount = suppressedCount,
            )
    }

internal fun BaselineResult.toReport(log: String = this.log): ReportBaseline =
    when (this) {
        is BaselineResult.Passed -> ReportBaseline(status, log = log)
        is BaselineResult.Timeout ->
            ReportBaseline(
                status,
                "Gradle exceeded ${timeoutSeconds}s; if the tests need more time, increase baselineTimeoutSeconds",
                log,
            )
        is BaselineResult.Error -> ReportBaseline(status, reason.describe(), log, reason.failedTests())
    }

private fun Reason.Baseline.failedTests(): List<String>? =
    when (this) {
        is Reason.BaselineTestsFailed -> failures.tests
        Reason.HitsMissingFromManifest,
        Reason.MutantListChangedDuringBaseline,
        Reason.TestTaskFailed,
        is Reason.Execution -> null
    }

private fun MutantResult.toReport(): ReportMutant =
    with(mutation) {
        ReportMutant(
            id,
            file,
            line,
            column,
            endLine,
            endColumn,
            mutatorName,
            original,
            replacement,
            outcome.status,
            outcome.reasonText(),
            outcome.log(),
            outcome.failedTests(),
        )
    }

internal val BaselineResult.status: BaselineStatus
    get() =
        when (this) {
            is BaselineResult.Passed -> BaselineStatus.PASSED
            is BaselineResult.Timeout -> BaselineStatus.TIMEOUT
            is BaselineResult.Error -> BaselineStatus.ERROR
        }

internal val MutantOutcome.status: MutantStatus
    get() =
        when (this) {
            MutantOutcome.NotReached -> MutantStatus.NO_COVERAGE
            is MutantOutcome.Survived -> MutantStatus.SURVIVED
            is MutantOutcome.Killed -> MutantStatus.KILLED
            is MutantOutcome.Timeout -> MutantStatus.TIMEOUT
            is MutantOutcome.Error -> MutantStatus.ERROR
        }

private fun MutantOutcome.log(): String? =
    when (this) {
        MutantOutcome.NotReached -> null
        is MutantOutcome.Survived -> log
        is MutantOutcome.Killed -> log
        is MutantOutcome.Timeout -> log
        is MutantOutcome.Error -> log
    }
