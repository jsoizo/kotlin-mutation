package com.jsoizo.mutation

internal fun evaluateCompletedTestRun(
    exitCode: Int,
    testResults: TestResults,
    testTaskFailed: Boolean,
    hits: Set<Int>,
    log: String,
): TestExecution {
    val (tests, failedTests) = testResults
    return when {
        exitCode == 1 && failedTests.isNotEmpty() ->
            TestExecution.Failed(log, hits, tests, KillCause.TestFailures(failedTests))
        exitCode == 1 && testTaskFailed ->
            TestExecution.Failed(log, hits, tests, KillCause.TestTaskFailure)
        exitCode != 0 || failedTests.isNotEmpty() ->
            TestExecution.Error(log, "Gradle exited with $exitCode, XML reported ${failedTests.size} failures")
        tests.keys.all { it.skipped } ->
            TestExecution.Error(log, "test result XML is missing or has no executed tests")
        else -> TestExecution.Passed(log, hits, tests)
    }
}

internal fun evaluateBaseline(run: TestExecution, manifestIds: Result<Set<Int>>): BaselineResult = when (run) {
    is TestExecution.Passed -> manifestIds.fold(
        onSuccess = { ids ->
            if (ids.containsAll(run.hits)) {
                BaselineResult.Passed(run.log, run.tests, run.hits)
            } else {
                BaselineResult.Error("baseline recorded hit IDs absent from manifest", run.log)
            }
        },
        onFailure = { error -> BaselineResult.Error("invalid manifest: ${error.reportMessage()}", run.log) },
    )
    is TestExecution.Failed -> BaselineResult.Error(
        testTaskFailureReason(run.cause) ?: "baseline tests failed",
        run.log,
        failedTestNames(run.cause),
    )
    is TestExecution.Error -> BaselineResult.Error(run.reason, run.log)
    is TestExecution.Timeout -> BaselineResult.Timeout(run.log, run.timeoutSeconds)
}

internal fun evaluateMutant(
    run: TestExecution,
    baseline: BaselineResult.Passed,
    activeId: Int,
    sitesUnchanged: Boolean,
): MutationVerdict {
    val unexpectedHit = if (run is TestExecution.Recorded && run.hits != setOf(activeId)) {
        "expected hit for $activeId, found ${run.hits.sorted()}"
    } else {
        null
    }
    val sitesChanged = "mutation sites changed after the baseline".takeUnless { sitesUnchanged }
    val invalidation = if (sitesChanged == null) unexpectedHit else joinReasons(unexpectedHit, sitesChanged)
    return when (run) {
        is TestExecution.Error -> MutationVerdict.Error(
            if (sitesChanged == null) run.reason else joinReasons(run.reason, sitesChanged),
            run.log,
        )
        is TestExecution.Passed -> {
            val inventoryChanged = unexpectedHit == null && run.tests != baseline.tests
            if (invalidation == null) {
                MutationVerdict.Survived(run.log, inventoryChanged)
            } else {
                MutationVerdict.Error(joinReasons(inventoryChangeReason(inventoryChanged), invalidation), run.log)
            }
        }
        is TestExecution.Failed -> {
            val inventoryChanged = unexpectedHit == null && run.tests != baseline.tests
            if (invalidation == null) {
                MutationVerdict.Killed(run.log, run.cause, inventoryChanged)
            } else {
                MutationVerdict.Error(
                    joinReasons(killReason(run.cause, inventoryChanged), invalidation),
                    run.log,
                    failedTestNames(run.cause),
                )
            }
        }
        is TestExecution.Timeout -> if (invalidation == null) {
            MutationVerdict.Timeout(run.log, run.timeoutSeconds)
        } else {
            MutationVerdict.Error(joinReasons(timeoutReason(run.timeoutSeconds), invalidation), run.log)
        }
    }
}

private fun joinReasons(previous: String?, next: String): String = if (previous == null) next else "$previous; $next"

internal fun Throwable.reportMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName.ifEmpty { javaClass.name }

internal fun timeoutReason(seconds: Int): String = "Gradle exceeded ${seconds}s"

internal fun inventoryChangeReason(changed: Boolean): String? = "test inventory differs from baseline".takeIf { changed }

internal fun failedTestNames(cause: KillCause): List<String>? = when (cause) {
    is KillCause.TestFailures -> cause.tests
    KillCause.TestTaskFailure -> null
}

internal fun killReason(cause: KillCause, inventoryChanged: Boolean): String? {
    val taskFailure = testTaskFailureReason(cause)
    val inventoryChange = inventoryChangeReason(inventoryChanged)
    return if (inventoryChange == null) taskFailure else joinReasons(taskFailure, inventoryChange)
}

private fun testTaskFailureReason(cause: KillCause): String? = when (cause) {
    is KillCause.TestFailures -> null
    KillCause.TestTaskFailure -> "test task failed without reporting a failed test"
}
