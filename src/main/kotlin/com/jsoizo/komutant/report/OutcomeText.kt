package com.jsoizo.komutant.report

import com.jsoizo.komutant.configuration.DiffScope
import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TargetResult

internal fun TargetOutcome.headline(name: String): String =
    when (this) {
        is TargetOutcome.ManifestUnavailable -> "$name: $summary $cause"
        is TargetOutcome.ManifestLoaded ->
            with(baseline.toReport()) {
                "$name baseline: $status" + reason?.let { " ($it)" }.orEmpty()
            }
    }

internal fun TargetOutcome.warnings(name: String): List<String> =
    when (this) {
        is TargetOutcome.ManifestUnavailable -> emptyList()
        is TargetPlan.ManifestLoaded -> listOfNotNull(skippedSourcesWarning(name))
        is TargetResult.ManifestLoaded ->
            listOfNotNull(
                finalBaseline
                    ?.takeIf { unreliable }
                    ?.toReport()
                    ?.let {
                        "$name did not pass its final run without a mutation (${it.reason}), so KILLED and TIMEOUT results can be wrong. " +
                            "A test may have left files or other state behind. See ${it.log}."
                    },
                skippedSourcesWarning(name),
            )
    }

private fun TargetOutcome.ManifestLoaded.skippedSourcesWarning(name: String): String? =
    "$name skipped sources outside the module directory: ${skippedSources.joinToString(", ")}"
        .takeIf { skippedSources.isNotEmpty() }

internal fun Collection<TargetOutcome>.unmatchedIncludesWarning(): String? = map { target ->
    when (target) {
        is TargetOutcome.ManifestUnavailable -> emptySet()
        is TargetOutcome.ManifestLoaded -> target.unmatchedIncludes.toSet()
    }
}
    .reduceOrNull(Set<String>::intersect)
    ?.takeIf { it.isNotEmpty() }
    ?.let { "No source file matches these include patterns: ${it.joinToString(", ")}" }

internal fun SourceDiff.summary(targets: Collection<TargetOutcome>, complete: Boolean = true): String {
    val range = "since $mergeBase, the merge base with $base"
    val (nothing, changedSources) =
        when (scope) {
            DiffScope.LINE ->
                "no line in a Kotlin source file of this module was changed" to "Kotlin source lines changed"
            DiffScope.FILE ->
                "no Kotlin source file of this module was added or modified" to "Kotlin source files added or modified"
        }
    return when {
        changedLines.isEmpty() -> "No mutants were selected because $nothing $range."
        complete && targets.all { it is TargetOutcome.ManifestLoaded && !it.hasMutants } ->
            "No mutants were selected because the $changedSources $range have no mutants to run."
        scope == DiffScope.LINE -> "Selected only the mutants on $changedSources $range."
        else -> "Selected only the mutants in $changedSources $range."
    }
}
