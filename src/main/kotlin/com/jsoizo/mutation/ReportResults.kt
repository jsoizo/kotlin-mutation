package com.jsoizo.mutation

import com.jsoizo.mutation.contract.MutatorName
import kotlinx.serialization.Serializable

internal enum class ReportStatus {
    PASSED, KILLED, SURVIVED, NO_COVERAGE, ERROR, TIMEOUT
}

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
    val baseline: ReportOutcome? = null,
    val mutants: List<ReportMutant>,
    val manifestError: ReportManifestError? = null,
    val skippedSources: List<String> = emptyList(),
)

@Serializable
internal data class ReportManifestError(val summary: String, val cause: String, val log: String)

@Serializable
internal data class ReportOutcome(
    val status: ReportStatus,
    val reason: String? = null,
    val log: String? = null,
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
    val status: ReportStatus,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)

internal fun TargetResult.toReport(): ReportTarget = when (this) {
    is TargetResult.ManifestUnavailable ->
        ReportTarget(mutants = emptyList(), manifestError = ReportManifestError(summary, cause, log))
    is TargetResult.ManifestLoaded -> ReportTarget(
        baseline.toReport(),
        mutants.map { (id, mutation, verdict) ->
            val outcome = verdict.toReport()
            ReportMutant(
                id, mutation.file, mutation.line, mutation.column, mutation.endLine, mutation.endColumn,
                mutation.mutatorName, mutation.original, mutation.replacement, outcome.status, outcome.reason, outcome.log,
                outcome.failedTests,
            )
        },
        skippedSources = skippedSources,
    )
}

internal fun ReportTarget.headline(name: String): String =
    manifestError?.let { "$name: ${it.summary} ${it.cause}" } ?: "$name baseline: ${baseline?.status}"

private fun BaselineResult.toReport(): ReportOutcome = when (this) {
    is BaselineResult.Passed -> ReportOutcome(ReportStatus.PASSED, log = log)
    is BaselineResult.Timeout -> ReportOutcome(ReportStatus.TIMEOUT, timeoutReason(timeoutSeconds), log)
    is BaselineResult.Error -> ReportOutcome(ReportStatus.ERROR, reason, log, failedTests)
}

private fun MutationVerdict.toReport(): ReportOutcome = when (this) {
    MutationVerdict.NoCoverage -> ReportOutcome(ReportStatus.NO_COVERAGE)
    is MutationVerdict.Survived -> ReportOutcome(ReportStatus.SURVIVED, inventoryChangeReason(testInventoryChanged), log)
    is MutationVerdict.Killed -> ReportOutcome(
        ReportStatus.KILLED,
        killReason(cause, testInventoryChanged),
        log,
        failedTestNames(cause),
    )
    is MutationVerdict.Timeout -> ReportOutcome(ReportStatus.TIMEOUT, timeoutReason(timeoutSeconds), log)
    is MutationVerdict.Error -> ReportOutcome(ReportStatus.ERROR, reason, log, failedTests)
}
