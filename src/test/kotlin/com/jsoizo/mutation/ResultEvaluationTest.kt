package com.jsoizo.mutation

import kotlin.test.Test
import kotlin.test.assertEquals

class ResultEvaluationTest {
    private val tests = mapOf(TestCase("Boundary", "equal", skipped = false) to 1)
    private val failedTests = listOf("Boundary.equal")
    private val baseline = BaselineResult.Passed("jvm/baseline.log", tests, setOf(1))
    private val log = "jvm/1.log"

    @Test
    fun observedTestFailuresTakePrecedenceOverTheTestRunFailure() {
        assertEquals(
            TestExecution.Failed(log, setOf(1), tests, KillCause.TestFailures(failedTests)),
            evaluateCompletedTestRun(1, TestResults(tests, failedTests), true, setOf(1), log),
        )
        assertEquals(
            TestExecution.Error(log, Reason.GradleFailed(exitCode = 0, failedTests = 1)),
            evaluateCompletedTestRun(0, TestResults(tests, failedTests), false, setOf(1), log),
        )
    }

    @Test
    fun passingBaselineRequiresAnUnchangedManifestContainingEveryRecordedHit() {
        val run = TestExecution.Passed(baseline.log, baseline.hits, baseline.tests)

        assertEquals(baseline, evaluateBaseline(run, setOf(1, 2), mutationsUnchanged = true))
        assertEquals(
            BaselineResult.Error(Reason.HitsMissingFromManifest, baseline.log),
            evaluateBaseline(run, setOf(2), mutationsUnchanged = true),
        )
        assertEquals(
            BaselineResult.Error(Reason.MutationsChangedDuringBaseline, baseline.log),
            evaluateBaseline(run, setOf(1, 2), mutationsUnchanged = false),
        )
    }

    @Test
    fun timeoutWithAMissingHitAndChangedSitesReportsBothErrorsInOrder() {
        val reached = TestExecution.Timeout(log, setOf(1), 4)
        val unreached = TestExecution.Timeout(log, emptySet(), 4)

        assertEquals(MutationVerdict.Timeout(log, 4), evaluateMutant(reached, baseline, 1, mutationsUnchanged = true, failFast = false))
        assertEquals(
            MutationVerdict.Error(
                listOf(Reason.TimedOut(4), Reason.UnexpectedHits(1, emptySet()), Reason.MutationsChangedAfterBaseline), log,
            ),
            evaluateMutant(unreached, baseline, 1, mutationsUnchanged = false, failFast = false),
        )
    }

    @Test
    fun invalidationRetainsFailedTestsAndReportsInventoryOnlyAfterAValidHit() {
        val changedTests = mapOf(TestCase("Boundary", "different", skipped = false) to 1)
        val failures = listOf("Boundary.different")
        val run = TestExecution.Failed(log, setOf(1), changedTests, KillCause.TestFailures(failures))

        assertEquals(
            MutationVerdict.Killed(log, KillCause.TestFailures(failures), testInventoryChanged = true),
            evaluateMutant(run, baseline, 1, mutationsUnchanged = true, failFast = false),
        )
        assertEquals(
            MutationVerdict.Error(listOf(Reason.TestInventoryChanged, Reason.MutationsChangedAfterBaseline), log, failures),
            evaluateMutant(run, baseline, 1, mutationsUnchanged = false, failFast = false),
        )
        assertEquals(
            MutationVerdict.Error(listOf(Reason.UnexpectedHits(1, setOf(2, 3))), log, failures),
            evaluateMutant(run.copy(hits = setOf(3, 2)), baseline, 1, mutationsUnchanged = true, failFast = false),
        )
    }

    @Test
    fun executionErrorsSkipHitValidationAndStillReportChangedSites() {
        val run = TestExecution.Error(log, Reason.NoExecutedTests)

        assertEquals(
            MutationVerdict.Error(listOf(Reason.NoExecutedTests, Reason.MutationsChangedAfterBaseline), log),
            evaluateMutant(run, baseline, 1, mutationsUnchanged = false, failFast = false),
        )
    }
}
