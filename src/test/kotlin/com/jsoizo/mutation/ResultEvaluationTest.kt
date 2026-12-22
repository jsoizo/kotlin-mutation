package com.jsoizo.mutation

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class ResultEvaluationTest {
    private val tests = mapOf(TestCase("Boundary", "equal", skipped = false) to 1)
    private val failedTests = listOf("Boundary.equal")
    private val baseline = BaselineResult.Passed("jvm/0.log", tests, setOf(1))
    private val log = "jvm/1.log"

    @Test
    fun observedTestFailuresTakePrecedenceOverTheTaskFailureMarker() {
        assertEquals(
            TestExecution.Failed(log, setOf(1), tests, KillCause.TestFailures(failedTests)),
            evaluateCompletedTestRun(1, TestResults(tests, failedTests), true, setOf(1), log),
        )
        assertEquals(
            TestExecution.Error(log, "Gradle exited with 0, XML reported 1 failures"),
            evaluateCompletedTestRun(0, TestResults(tests, failedTests), false, setOf(1), log),
        )
    }

    @Test
    fun passingBaselineRequiresAValidManifestContainingEveryRecordedHit() {
        val run = TestExecution.Passed(baseline.log, baseline.hits, baseline.tests)

        assertEquals(baseline, evaluateBaseline(run, Result.success(setOf(1, 2))))
        assertEquals(
            BaselineResult.Error("baseline recorded hit IDs absent from manifest", baseline.log),
            evaluateBaseline(run, Result.success(setOf(2))),
        )
        assertEquals(
            BaselineResult.Error("invalid manifest: IOException", baseline.log),
            evaluateBaseline(run, Result.failure(IOException())),
        )
    }

    @Test
    fun baselineRunFailureTakesPrecedenceOverInvalidManifest() {
        val invalidManifest = Result.failure<Set<Int>>(IOException("unreadable"))
        val run = TestExecution.Failed(baseline.log, baseline.hits, tests, KillCause.TestFailures(failedTests))

        assertEquals(
            BaselineResult.Error("baseline tests failed", baseline.log, failedTests),
            evaluateBaseline(run, invalidManifest),
        )
        assertEquals(
            BaselineResult.Timeout(baseline.log, 180),
            evaluateBaseline(TestExecution.Timeout(baseline.log, emptySet(), 180), invalidManifest),
        )
    }

    @Test
    fun timeoutWithAMissingHitAndChangedSitesReportsBothErrorsInOrder() {
        val reached = TestExecution.Timeout(log, setOf(1), 4)
        val unreached = TestExecution.Timeout(log, emptySet(), 4)

        assertEquals(MutationVerdict.Timeout(log, 4), evaluateMutant(reached, baseline, 1, sitesUnchanged = true))
        assertEquals(
            MutationVerdict.Error("Gradle exceeded 4s; expected hit for 1, found []; mutation sites changed after the baseline", log),
            evaluateMutant(unreached, baseline, 1, sitesUnchanged = false),
        )
    }

    @Test
    fun invalidationRetainsFailedTestsAndReportsInventoryOnlyAfterAValidHit() {
        val changedTests = mapOf(TestCase("Boundary", "different", skipped = false) to 1)
        val failures = listOf("Boundary.different")
        val run = TestExecution.Failed(log, setOf(1), changedTests, KillCause.TestFailures(failures))

        assertEquals(
            MutationVerdict.Killed(log, KillCause.TestFailures(failures), testInventoryChanged = true),
            evaluateMutant(run, baseline, 1, sitesUnchanged = true),
        )
        assertEquals(
            MutationVerdict.Error("test inventory differs from baseline; mutation sites changed after the baseline", log, failures),
            evaluateMutant(run, baseline, 1, sitesUnchanged = false),
        )
        assertEquals(
            MutationVerdict.Error("expected hit for 1, found [2, 3]", log, failures),
            evaluateMutant(run.copy(hits = setOf(3, 2)), baseline, 1, sitesUnchanged = true),
        )
    }

    @Test
    fun executionErrorsSkipHitValidationAndStillReportChangedSites() {
        val run = TestExecution.Error(log, "invalid test XML")

        assertEquals(
            MutationVerdict.Error("invalid test XML; mutation sites changed after the baseline", log),
            evaluateMutant(run, baseline, 1, sitesUnchanged = false),
        )
    }
}
