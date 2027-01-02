package com.jsoizo.komutant.checks

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

fun readReport(file: File): MutationReport = read(file)

fun readPlan(file: File): MutationPlan = read(file)

private inline fun <reified T> read(file: File): T =
    try {
        json.decodeFromString(file.readText())
    } catch (error: SerializationException) {
        throw IllegalStateException("$file does not have the expected format.", error)
    }

enum class BaselineStatus {
    PASSED,
    ERROR,
    TIMEOUT,
}

enum class MutantStatus {
    KILLED,
    SURVIVED,
    NO_COVERAGE,
    ERROR,
    TIMEOUT,
}

/** The fields of report.json that the build checks. See schemas/report-v1.schema.json for the whole format. */
@Serializable
data class MutationReport(
    val schemaVersion: Int,
    val complete: Boolean,
    val excludedTests: List<String>? = null,
    val includedOperators: List<String>? = null,
    val includedFiles: List<String>? = null,
    val excludedFiles: List<String>? = null,
    val diff: Diff? = null,
    val targets: Map<String, ReportTarget>,
)

@Serializable
data class ReportTarget(
    val baseline: Baseline? = null,
    val mutants: List<Mutant>,
    val finalBaseline: Baseline? = null,
)

@Serializable
data class Mutant(
    val id: Int,
    val file: String,
    val line: Int,
    val column: Int,
    val original: String,
    val replacement: String,
    val status: MutantStatus,
    val reason: String? = null,
    val log: String? = null,
    val failedTests: List<String>? = null,
)

/** The fields of plan.json that the build checks. See schemas/plan-v1.schema.json for the whole format. */
@Serializable
data class MutationPlan(
    val schemaVersion: Int,
    val complete: Boolean,
    val requestedTargets: List<String>,
    val diff: Diff? = null,
    val targets: Map<String, PlanTarget>,
)

@Serializable
data class PlanTarget(
    val baseline: Baseline? = null,
    val manifestError: ManifestError? = null,
    val mutantsByFile: Map<String, Int>? = null,
    val noCoverageCount: Int? = null,
    val testTimes: List<TestTime>? = null,
)

@Serializable
data class Baseline(
    val status: BaselineStatus,
    val reason: String? = null,
    val log: String,
    val failedTests: List<String>? = null,
)

@Serializable data class ManifestError(val log: String)

@Serializable data class TestTime(val test: String, val milliseconds: Long)

@Serializable data class Diff(val base: String, val mergeBase: String, val scope: String? = null)
