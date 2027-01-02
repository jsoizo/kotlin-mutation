package com.jsoizo.komutant.report

import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.result.TestTime
import com.jsoizo.komutant.result.buildErrors
import com.jsoizo.komutant.result.mutantsByFile
import com.jsoizo.komutant.result.noCoverageCount
import com.jsoizo.komutant.result.slowestFirst
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal fun TargetResult.consoleLines(target: String, output: File): List<String> =
    when (this) {
        is TargetOutcome.ManifestUnavailable -> describe(target, output)
        is TargetResult.ManifestLoaded ->
            describeBaseline(target, output) +
                describeSuppressed(target) +
                mutants.map { (_, mutation, outcome) ->
                    "$target ${mutation.file}:${mutation.line}:${mutation.column} ${outcome.status}"
                }
    }

internal fun TargetPlan.consoleLines(target: String, logs: File): List<String> =
    when (this) {
        is TargetOutcome.ManifestUnavailable -> describe(target, logs)
        is TargetPlan.BaselineFailed -> describeBaseline(target, logs) + describeSuppressed(target)
        is TargetPlan.Executable -> describe(target)
    }

private fun TargetOutcome.ManifestUnavailable.describe(target: String, logs: File): List<String> =
    listOf(headline(target)) + buildErrors + "Build log: ${logs.resolve(log)}"

private fun TargetOutcome.ManifestLoaded.describeSuppressed(target: String): List<String> =
    when (suppressedCount) {
        0 -> emptyList()
        1 -> listOf("$target: 1 mutant suppressed by comments")
        else -> listOf("$target: $suppressedCount mutants suppressed by comments")
    }

private fun TargetOutcome.ManifestLoaded.describeBaseline(target: String, logs: File): List<String> {
    val baseline = baseline
    if (baseline is BaselineResult.Passed) return listOf(headline(target))
    val log = logs.resolve(baseline.log)
    val errors =
        when (baseline) {
            is BaselineResult.Timeout -> emptyList()
            is BaselineResult.Error ->
                when (baseline.reason) {
                    is Reason.GradleFailed,
                    Reason.TestTaskFailed -> buildErrors(log)
                    is Reason.BaselineTestsFailed,
                    Reason.HitsMissingFromManifest,
                    Reason.MutantListChangedDuringBaseline,
                    Reason.NoExecutedTests,
                    is Reason.RunUnreadable -> emptyList()
                }
        }
    return listOf(headline(target)) + errors + "Baseline log: $log"
}

internal fun TargetPlan.Executable.describe(name: String): List<String> {
    val total = mutationsToRun.size
    val mutantLabel = if (total == 1) "mutant" else "mutants"
    val rows =
        mutantsByFile().map { (file, count) -> Triple("$count", "(${(count * 100.0 / total).roundToInt()}%)", file) }
    val countWidth = rows.maxOfOrNull { (count) -> count.length } ?: 0
    val shareWidth = rows.maxOfOrNull { (_, share) -> share.length } ?: 0
    return listOf("$name: $total $mutantLabel to run, $noCoverageCount not reached by the baseline") +
        rows.map { (count, share, file) -> "  ${count.padStart(countWidth)} ${share.padStart(shareWidth)}  $file" } +
        describeSuppressed(name) +
        describeSlowestTests(name, testTimes)
}

private fun describeSlowestTests(name: String, times: List<TestTime>): List<String> {
    if (times.isEmpty()) return listOf("$name: test times are not available")
    val rows = times.slowestFirst().take(10).map { "%.3fs".format(Locale.ROOT, it.milliseconds / 1000.0) to it.test }
    val timeWidth = rows.maxOf { (time) -> time.length }
    return listOf("$name: slowest tests in the baseline") +
        rows.map { (time, test) -> "  ${time.padStart(timeWidth)}  $test" }
}
