package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

internal enum class Status {
    PASSED, FAILED, KILLED, SURVIVED, NO_COVERAGE, ERROR, TIMEOUT
}

@Serializable
internal data class Report(val schemaVersion: Int, val targets: Map<String, TargetResult>)

@Serializable
internal data class TargetResult(
    val baseline: Outcome,
    val mutants: List<Mutant>,
    @Transient val manifestError: String? = null,
) {
    val failed: Boolean get() = baseline.status != Status.PASSED || mutants.any { it.status == Status.ERROR }
}

@Serializable
internal data class Outcome(
    val status: Status,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)

@Serializable
internal data class Mutant(
    val id: Int,
    val file: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val mutatorName: String,
    val original: String,
    val replacement: String,
    val status: Status,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)
