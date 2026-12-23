package com.jsoizo.mutation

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
    data class Error(override val log: String, val reason: String) : TestExecution
}

internal sealed interface BaselineResult {
    data class Passed(val log: String, val tests: Map<TestCase, Int>, val hits: Set<Int>) : BaselineResult
    data class Timeout(val log: String, val timeoutSeconds: Int) : BaselineResult
    data class Error(val reason: String, val log: String, val failedTests: List<String>? = null) : BaselineResult
}

internal sealed interface MutationVerdict {
    data object NoCoverage : MutationVerdict
    data class Survived(val log: String, val testInventoryChanged: Boolean) : MutationVerdict
    data class Killed(val log: String, val cause: KillCause, val testInventoryChanged: Boolean) : MutationVerdict
    data class Timeout(val log: String, val timeoutSeconds: Int) : MutationVerdict
    data class Error(
        val reason: String,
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

internal sealed interface TargetResult {
    val baseline: BaselineResult
    val failed: Boolean

    /** The run stopped before the baseline because it has no list of mutations. */
    data class Unmeasured(override val baseline: BaselineResult.Error, val manifestError: String) : TargetResult {
        override val failed get() = true
    }

    data class Measured(
        override val baseline: BaselineResult,
        val mutants: List<MutantResult>,
        val skippedSources: List<String>,
    ) : TargetResult {
        override val failed get() = baseline !is BaselineResult.Passed || mutants.any { it.verdict is MutationVerdict.Error }
    }
}

internal data class MutantResult(
    val site: MutationSite,
    val verdict: MutationVerdict,
)
