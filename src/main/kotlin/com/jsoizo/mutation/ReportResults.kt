package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

internal enum class ReportStatus {
    PASSED, KILLED, SURVIVED, NO_COVERAGE, ERROR, TIMEOUT
}

@Serializable
internal data class Report(val schemaVersion: Int, val targets: Map<String, ReportTarget>)

@Serializable
internal data class ReportTarget(
    val baseline: ReportOutcome,
    val mutants: List<ReportMutant>,
    @Transient val manifestError: String? = null,
)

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
    val mutatorName: String,
    val original: String,
    val replacement: String,
    val status: ReportStatus,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)

internal fun TargetResult.toReport(): ReportTarget = ReportTarget(
    baseline.toReport(),
    mutants.map { mutant ->
        val outcome = mutant.verdict.toReport()
        ReportMutant(
            mutant.id, mutant.file, mutant.line, mutant.column, mutant.endLine, mutant.endColumn,
            mutant.mutatorName, mutant.original, mutant.replacement, outcome.status, outcome.reason, outcome.log,
            outcome.failedTests,
        )
    },
    manifestError,
)

internal fun BaselineResult.toReport(): ReportOutcome = when (this) {
    is BaselineResult.Passed -> ReportOutcome(ReportStatus.PASSED, log = log)
    is BaselineResult.Timeout -> ReportOutcome(ReportStatus.TIMEOUT, timeoutReason(timeoutSeconds), log)
    is BaselineResult.Error -> ReportOutcome(ReportStatus.ERROR, reason, log, failedTests)
}

internal fun MutationVerdict.toReport(): ReportOutcome = when (this) {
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
