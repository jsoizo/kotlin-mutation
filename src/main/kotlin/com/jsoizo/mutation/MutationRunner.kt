package com.jsoizo.mutation

import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue

private const val BASELINE_TIMEOUT_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner(
    private val build: MutationBuild,
    private val fixedTimeoutSeconds: Int?,
    private val failFast: Boolean,
) {
    fun run(): TargetResult {
        val manifest = when (val preparation = build.prepare()) {
            is Preparation.Failed -> return preparation.error
            is Preparation.Ready -> preparation.manifest
        }
        val sites = manifest.mutations.sortedBy { it.id }
        val baselineTimeout = fixedTimeoutSeconds ?: BASELINE_TIMEOUT_SECONDS
        val (baselineRun, baselineDuration) = measureTimedValue {
            build.runTests(activeId = 0, TimeLimit(baselineTimeout, baselineTimeout), failFast = false)
        }
        val mutantTimeout = fixedTimeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val mutantLimit = TimeLimit(maxOf(baselineTimeout, mutantTimeout), mutantTimeout)
        val ids = sites.mapTo(mutableSetOf()) { it.id }
        val baseline = evaluateBaseline(baselineRun, ids, build.sitesUnchanged(manifest))
        val outcomes = sites.map { site ->
            val verdict = when {
                baseline !is BaselineResult.Passed -> MutationVerdict.Error("baseline did not pass")
                site.id !in baseline.hits -> MutationVerdict.NoCoverage
                else -> {
                    val run = build.runTests(site.id, mutantLimit, failFast)
                    evaluateMutant(run, baseline, site.id, build.sitesUnchanged(manifest), failFast)
                }
            }
            MutantResult(site, verdict)
        }
        return TargetResult.ManifestLoaded(baseline, outcomes, manifest.skippedSources)
    }
}
