package com.jsoizo.mutation

internal fun evaluateCompletedTestRun(
    exitCode: Int,
    testResults: TestResults,
    testRunFailed: Boolean,
    hits: Set<Int>,
    log: String,
): TestExecution {
    val (tests, failedTests) = testResults
    return when {
        exitCode == 1 && failedTests.isNotEmpty() ->
            TestExecution.Failed(log, hits, tests, KillCause.TestFailures(failedTests))
        exitCode == 1 && testRunFailed ->
            TestExecution.Failed(log, hits, tests, KillCause.TestTaskFailure)
        exitCode != 0 || failedTests.isNotEmpty() ->
            TestExecution.Error(log, Reason.GradleFailed(exitCode, failedTests.size))
        tests.keys.all { it.skipped } ->
            TestExecution.Error(log, Reason.NoExecutedTests)
        else -> TestExecution.Passed(log, hits, tests)
    }
}

internal fun evaluateBaseline(run: TestExecution, manifestIds: Set<Int>, mutationsUnchanged: Boolean): BaselineResult = when (run) {
    is TestExecution.Passed -> when {
        !mutationsUnchanged -> BaselineResult.Error(Reason.MutationsChangedDuringBaseline, run.log)
        !manifestIds.containsAll(run.hits) -> BaselineResult.Error(Reason.HitsMissingFromManifest, run.log)
        else -> BaselineResult.Passed(run.log, run.tests, run.hits)
    }
    is TestExecution.Failed -> when (run.cause) {
        is KillCause.TestFailures -> BaselineResult.Error(Reason.BaselineTestsFailed(run.cause.tests), run.log)
        KillCause.TestTaskFailure -> BaselineResult.Error(Reason.TestTaskFailed, run.log)
    }
    is TestExecution.Error -> BaselineResult.Error(run.reason, run.log)
    is TestExecution.Timeout -> BaselineResult.Timeout(run.log, run.timeoutSeconds)
}

internal fun evaluateMutant(
    run: TestExecution,
    baseline: BaselineResult.Passed,
    activeId: Int,
    mutationsUnchanged: Boolean,
    failFast: Boolean,
): MutationVerdict {
    val unexpectedHits = (run as? TestExecution.Recorded)?.hits?.takeIf { it != setOf(activeId) }
    fun inventoryChanged(tests: Map<TestCase, Int>) = unexpectedHits == null && tests != baseline.tests

    val verdict = when (run) {
        is TestExecution.Error -> MutationVerdict.Error(listOf(run.reason), run.log)
        is TestExecution.Passed -> MutationVerdict.Survived(run.log, inventoryChanged(run.tests))
        is TestExecution.Failed -> MutationVerdict.Killed(run.log, run.cause, !failFast && inventoryChanged(run.tests))
        is TestExecution.Timeout -> MutationVerdict.Timeout(run.log, run.timeoutSeconds)
    }
    val invalidations = listOfNotNull(
        unexpectedHits?.let { Reason.UnexpectedHits(activeId, it) },
        Reason.MutationsChangedAfterBaseline.takeUnless { mutationsUnchanged },
    )
    return if (invalidations.isEmpty()) {
        verdict
    } else {
        MutationVerdict.Error(verdict.reasons() + invalidations, run.log, verdict.failedTests())
    }
}

internal fun MutationVerdict.reasons(): List<Reason> = when (this) {
    MutationVerdict.NoCoverage -> emptyList()
    is MutationVerdict.Survived -> listOfNotNull(Reason.TestInventoryChanged.takeIf { testInventoryChanged })
    is MutationVerdict.Killed -> listOfNotNull(
        Reason.TestTaskFailed.takeIf { cause is KillCause.TestTaskFailure },
        Reason.TestInventoryChanged.takeIf { testInventoryChanged },
    )
    is MutationVerdict.Timeout -> listOf(Reason.TimedOut(timeoutSeconds))
    is MutationVerdict.Error -> reasons
}

internal fun MutationVerdict.failedTests(): List<String>? = when (this) {
    is MutationVerdict.Killed -> (cause as? KillCause.TestFailures)?.tests
    is MutationVerdict.Error -> failedTests
    is MutationVerdict.Survived, is MutationVerdict.Timeout, MutationVerdict.NoCoverage -> null
}
