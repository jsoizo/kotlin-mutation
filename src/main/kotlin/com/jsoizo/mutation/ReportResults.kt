package com.jsoizo.mutation

import com.jsoizo.mutation.contract.MutatorName
import kotlinx.serialization.Serializable

internal enum class BaselineStatus { PASSED, ERROR, TIMEOUT }

internal enum class MutantStatus { KILLED, SURVIVED, NO_COVERAGE, ERROR, TIMEOUT }

@Serializable
internal data class Report(
    val schemaVersion: Int,
    val excludedTests: List<String> = emptyList(),
    val excludedOperators: List<String> = emptyList(),
    val excludedCalls: List<String> = emptyList(),
    val targets: Map<String, ReportTarget>,
)

@Serializable
internal data class ReportTarget(
    val baseline: ReportBaseline? = null,
    val mutants: List<ReportMutant>,
    val finalBaseline: ReportBaseline? = null,
    val manifestError: ReportManifestError? = null,
    val skippedSources: List<String> = emptyList(),
)

@Serializable
internal data class ReportManifestError(val summary: String, val cause: String, val log: String)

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

internal fun TargetResult.toReport(): ReportTarget = when (this) {
    is TargetResult.ManifestUnavailable ->
        ReportTarget(mutants = emptyList(), manifestError = ReportManifestError(summary, cause, log))
    is TargetResult.ManifestLoaded ->
        ReportTarget(baseline.toReport(), mutants.map { it.toReport() }, finalBaseline?.toReport(), skippedSources = skippedSources)
}

private fun BaselineResult.toReport(): ReportBaseline = when (this) {
    is BaselineResult.Passed -> ReportBaseline(status, log = log)
    is BaselineResult.Timeout -> ReportBaseline(status, Reason.TimedOut(timeoutSeconds).describe(), log)
    is BaselineResult.Error ->
        ReportBaseline(status, reason.describe(), log, (reason as? Reason.BaselineTestsFailed)?.tests)
}

private fun MutantResult.toReport(): ReportMutant = with(mutation) {
    ReportMutant(
        id, file, line, column, endLine, endColumn, mutatorName, original, replacement,
        verdict.status, verdict.reasonText(), verdict.log(), verdict.failedTests(),
    )
}

internal val BaselineResult.status: BaselineStatus
    get() = when (this) {
        is BaselineResult.Passed -> BaselineStatus.PASSED
        is BaselineResult.Timeout -> BaselineStatus.TIMEOUT
        is BaselineResult.Error -> BaselineStatus.ERROR
    }

internal val MutationVerdict.status: MutantStatus
    get() = when (this) {
        MutationVerdict.NoCoverage -> MutantStatus.NO_COVERAGE
        is MutationVerdict.Survived -> MutantStatus.SURVIVED
        is MutationVerdict.Killed -> MutantStatus.KILLED
        is MutationVerdict.Timeout -> MutantStatus.TIMEOUT
        is MutationVerdict.Error -> MutantStatus.ERROR
    }

private fun MutationVerdict.log(): String? = when (this) {
    MutationVerdict.NoCoverage -> null
    is MutationVerdict.Survived -> log
    is MutationVerdict.Killed -> log
    is MutationVerdict.Timeout -> log
    is MutationVerdict.Error -> log
}

internal fun MutationVerdict.reasonText(): String? =
    reasons().takeIf { it.isNotEmpty() }?.joinToString("; ") { it.describe() }

internal fun Reason.describe(): String = when (this) {
    Reason.BaselineDidNotPass -> "baseline did not pass"
    is Reason.BaselineTestsFailed -> "baseline tests failed"
    Reason.HitsMissingFromManifest -> "baseline recorded hit IDs absent from manifest"
    Reason.MutationsChangedDuringBaseline -> "mutation sites changed during the baseline"
    Reason.MutationsChangedAfterBaseline -> "mutation sites changed after the baseline"
    Reason.NoExecutedTests -> "test result XML is missing or has no executed tests"
    Reason.TestInventoryChanged -> "test inventory differs from baseline"
    Reason.TestTaskFailed -> "test task failed without reporting a failed test"
    is Reason.GradleFailed -> "Gradle exited with $exitCode, XML reported $failedTests failures"
    is Reason.RunUnreadable -> message
    is Reason.TimedOut -> "Gradle exceeded ${seconds}s"
    is Reason.UnexpectedHits -> "expected hit for $expected, found ${hits.sorted()}"
}

internal fun TargetResult.headline(name: String): String = when (this) {
    is TargetResult.ManifestUnavailable -> "$name: $summary $cause"
    is TargetResult.ManifestLoaded -> "$name baseline: ${baseline.status}"
}

/** Messages about [name] that affect how to read its results. */
internal fun TargetResult.warnings(name: String): List<String> = when (this) {
    is TargetResult.ManifestUnavailable -> emptyList()
    is TargetResult.ManifestLoaded -> listOfNotNull(
        finalBaseline?.takeIf { unreliable }?.toReport()?.let {
            "$name did not pass its final run without a mutation (${it.reason}), so KILLED and TIMEOUT results can be wrong. " +
                "A test may have left files or other state behind. See ${it.log}."
        },
        "$name skipped sources outside the module directory: ${skippedSources.joinToString(", ")}".takeIf { skippedSources.isNotEmpty() },
    )
}

internal fun Throwable.reportMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName.ifEmpty { javaClass.name }
