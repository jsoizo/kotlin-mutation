package com.jsoizo.mutation

import com.jsoizo.mutation.contract.Mutation

internal sealed interface TestExecution {
    val log: String

    sealed interface Recorded : TestExecution {
        val hits: Set<Int>
    }

    data class Passed(
        override val log: String,
        override val hits: Set<Int>,
        val tests: Map<TestCase, Int>,
    ) : Recorded

    data class Failed(
        override val log: String,
        override val hits: Set<Int>,
        val tests: Map<TestCase, Int>,
        val cause: KillCause,
    ) : Recorded

    data class Timeout(override val log: String, override val hits: Set<Int>, val timeoutSeconds: Int) : Recorded
    data class Error(override val log: String, val reason: Reason) : TestExecution
}

internal sealed interface BaselineResult {
    data class Passed(val log: String, val tests: Map<TestCase, Int>, val hits: Set<Int>) : BaselineResult
    data class Timeout(val log: String, val timeoutSeconds: Int) : BaselineResult
    data class Error(val reason: Reason, val log: String) : BaselineResult
}

internal sealed interface MutationVerdict {
    data object NoCoverage : MutationVerdict
    data class Survived(val log: String, val testInventoryChanged: Boolean) : MutationVerdict
    data class Killed(val log: String, val cause: KillCause, val testInventoryChanged: Boolean) : MutationVerdict
    data class Timeout(val log: String, val timeoutSeconds: Int) : MutationVerdict
    data class Error(
        val reasons: List<Reason>,
        val log: String? = null,
        val failedTests: List<String>? = null,
    ) : MutationVerdict
}

internal sealed interface KillCause {
    data class TestFailures(val tests: List<String>) : KillCause {
        init {
            require(tests.isNotEmpty()) { "TestFailures requires at least one failed test" }
        }
    }

    data object TestTaskFailure : KillCause
}

/** Explains a result. [describe] returns the text for the reports. */
internal sealed interface Reason {
    data object BaselineDidNotPass : Reason
    data object HitsMissingFromManifest : Reason
    data object MutationsChangedDuringBaseline : Reason
    data object MutationsChangedAfterBaseline : Reason
    data object NoExecutedTests : Reason
    data object TestInventoryChanged : Reason
    data object TestTaskFailed : Reason
    data class BaselineTestsFailed(val tests: List<String>) : Reason
    data class GradleFailed(val exitCode: Int, val failedTests: Int) : Reason
    data class RunUnreadable(val message: String) : Reason
    data class TimedOut(val seconds: Int) : Reason
    data class UnexpectedHits(val expected: Int, val hits: Set<Int>) : Reason
}

internal sealed interface TargetResult {
    val failed: Boolean

    data class ManifestUnavailable(val summary: String, val cause: String, val log: String) : TargetResult {
        override val failed get() = true
    }

    /** [finalBaseline] is `null` if no mutant was detected, because only a detected mutant can be a false result. */
    data class ManifestLoaded(
        val baseline: BaselineResult,
        val mutants: List<MutantResult>,
        val skippedSources: List<String>,
        val finalBaseline: BaselineResult?,
    ) : TargetResult {
        val unreliable get() = finalBaseline != null && finalBaseline !is BaselineResult.Passed
        override val failed
            get() = unreliable || baseline !is BaselineResult.Passed || mutants.any { it.verdict is MutationVerdict.Error }
    }
}

internal data class MutantResult(val id: Int, val mutation: Mutation, val verdict: MutationVerdict)
