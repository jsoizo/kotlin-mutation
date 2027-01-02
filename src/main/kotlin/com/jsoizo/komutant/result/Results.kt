package com.jsoizo.komutant.result

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.contract.Mutation
import com.jsoizo.komutant.contract.MutationManifest
import kotlin.time.Duration

internal sealed interface TestExecution {
    val log: String
    val hits: Set<Int>?

    sealed interface Recorded : TestExecution {
        override val hits: Set<Int>
    }

    data class Passed(
        override val log: String,
        override val hits: Set<Int>,
        val tests: Map<TestCase, Int>,
        val testTimes: List<TestTime> = emptyList(),
        val testClassesByHit: Map<Int, Set<String>> = emptyMap(),
    ) : Recorded

    data class Failed(
        override val log: String,
        override val hits: Set<Int>,
        val tests: Map<TestCase, Int>,
        val cause: KillCause,
    ) : Recorded

    data class Timeout(override val log: String, override val hits: Set<Int>, val timeoutSeconds: Int) : Recorded

    data class Error(override val log: String, val reason: Reason.Execution, override val hits: Set<Int>? = null) :
        TestExecution
}

internal sealed interface BaselineResult {
    val log: String

    sealed interface Failed : BaselineResult

    data class Passed(
        override val log: String,
        val tests: Map<TestCase, Int>,
        val hits: Set<Int>,
        val testTimes: List<TestTime> = emptyList(),
        val testClassesByHit: Map<Int, Set<String>> = emptyMap(),
    ) : BaselineResult

    data class Timeout(override val log: String, val timeoutSeconds: Int) : Failed

    data class Error(val reason: Reason.Baseline, override val log: String) : Failed
}

internal sealed interface MutantOutcome {
    data object NotReached : MutantOutcome

    data class Survived(val log: String, val testInventoryChanged: Boolean) : MutantOutcome

    data class Killed(val log: String, val cause: KillCause, val testInventoryChanged: Boolean) : MutantOutcome

    data class Timeout(val log: String, val timeoutSeconds: Int) : MutantOutcome

    @ConsistentCopyVisibility
    data class Error
    private constructor(
        val reasons: List<Reason.Mutant>,
        val log: String?,
        val testFailures: KillCause.TestFailures?,
    ) : MutantOutcome {
        constructor(
            firstReason: Reason.Mutant,
            additionalReasons: List<Reason.Mutant> = emptyList(),
            log: String? = null,
            testFailures: KillCause.TestFailures? = null,
        ) : this(nonEmptyList(firstReason, additionalReasons), log, testFailures)
    }
}

internal sealed interface KillCause {
    @ConsistentCopyVisibility
    data class TestFailures private constructor(val tests: List<String>) : KillCause {
        constructor(
            firstTest: String,
            additionalTests: List<String> = emptyList(),
        ) : this(nonEmptyList(firstTest, additionalTests))
    }

    data object TestTaskFailure : KillCause
}

private fun <T> nonEmptyList(first: T, rest: List<T>): List<T> =
    buildList(1 + rest.size) {
        add(first)
        addAll(rest)
    }

internal sealed interface Reason {
    sealed interface Baseline : Reason

    sealed interface Mutant : Reason

    sealed interface Execution : Baseline, Mutant

    data object NoExecutedTests : Execution

    data class GradleFailed(val exitCode: Int, val failedTests: Int) : Execution

    data class RunUnreadable(val message: String) : Execution

    data object TestTaskFailed : Baseline, Mutant

    data object HitsMissingFromManifest : Baseline

    data object MutantListChangedDuringBaseline : Baseline

    data class BaselineTestsFailed(val failures: KillCause.TestFailures) : Baseline

    data object BaselineDidNotPass : Mutant

    data object MutantListChangedAfterBaseline : Mutant

    data object TestInventoryChanged : Mutant

    data class TimedOut(val seconds: Int) : Mutant

    data class UnexpectedHits(val expected: Int, val hits: Set<Int>) : Mutant
}

internal sealed interface TargetOutcome {
    val failed: Boolean

    sealed interface ManifestLoaded : TargetOutcome {
        val baseline: BaselineResult
        val hasMutants: Boolean
        val skippedSources: List<String>
        val unmatchedIncludes: List<String>
        val suppressedCount: Int
    }

    data class ManifestUnavailable(
        val summary: String,
        val cause: String,
        val log: String,
        val buildErrors: List<String> = emptyList(),
    ) : TargetPlan, TargetResult {
        override val failed
            get() = true
    }
}

internal sealed interface TargetPlan : TargetOutcome {
    sealed interface ManifestLoaded : TargetPlan, TargetOutcome.ManifestLoaded {
        val manifest: MutationManifest
        val mutations: Map<Int, Mutation>
        override val hasMutants
            get() = mutations.isNotEmpty()

        override val skippedSources
            get() = manifest.skippedSources

        override val unmatchedIncludes
            get() = manifest.unmatchedIncludes
    }

    data class Executable(
        override val manifest: MutationManifest,
        override val baseline: BaselineResult.Passed,
        val baselineDuration: Duration,
        val changedLines: ChangedLines?,
    ) : ManifestLoaded {
        override val mutations = manifest.mutationsIn(changedLines)
        override val suppressedCount = manifest.suppressedCountIn(changedLines)
        val mutationsToRun = mutations.filterKeys { it in baseline.hits }
        val testTimes
            get() = baseline.testTimes

        override val failed
            get() = false
    }

    data class BaselineFailed(
        override val manifest: MutationManifest,
        override val baseline: BaselineResult.Failed,
        val changedLines: ChangedLines?,
    ) : ManifestLoaded {
        override val mutations = manifest.mutationsIn(changedLines)
        override val suppressedCount = manifest.suppressedCountIn(changedLines)
        override val failed
            get() = true

        fun toResult(): TargetResult.ManifestLoaded =
            TargetResult.ManifestLoaded(
                baseline,
                mutations.map { (id, mutation) ->
                    MutantResult(id, mutation, MutantOutcome.Error(Reason.BaselineDidNotPass))
                },
                skippedSources,
                unmatchedIncludes,
                suppressedCount,
                finalBaseline = null,
            )
    }
}

private fun MutationManifest.mutationsIn(changedLines: ChangedLines?): Map<Int, Mutation> =
    mutations.associateTo(sortedMapOf()) { it.id to it.mutation }.filterValues { it.isSelected(changedLines) }

private fun MutationManifest.suppressedCountIn(changedLines: ChangedLines?): Int = suppressedMutations.count {
    it.isSelected(changedLines)
}

private fun Mutation.isSelected(changedLines: ChangedLines?): Boolean =
    changedLines == null || changedLines.overlap(file, line..endLine)

internal fun TargetPlan.Executable.mutantsByFile(): Map<String, Int> =
    mutationsToRun.values
        .groupingBy { it.file }
        .eachCount()
        .toList()
        .sortedWith(compareByDescending<Pair<String, Int>> { (_, count) -> count }.thenBy { (file, _) -> file })
        .toMap()

internal val TargetPlan.Executable.noCoverageCount: Int
    get() = mutations.size - mutationsToRun.size

internal sealed interface TargetResult : TargetOutcome {
    data class ManifestLoaded(
        override val baseline: BaselineResult,
        val mutants: List<MutantResult>,
        override val skippedSources: List<String>,
        override val unmatchedIncludes: List<String>,
        override val suppressedCount: Int,
        val finalBaseline: BaselineResult?,
    ) : TargetResult, TargetOutcome.ManifestLoaded {
        override val hasMutants
            get() = mutants.isNotEmpty()

        val unreliable
            get() = finalBaseline != null && finalBaseline !is BaselineResult.Passed

        override val failed
            get() =
                unreliable || baseline !is BaselineResult.Passed || mutants.any { it.outcome is MutantOutcome.Error }
    }
}

internal data class MutantResult(val id: Int, val mutation: Mutation, val outcome: MutantOutcome)
