package com.jsoizo.mutation

internal fun evaluateCompletedTestRun(
    exitCode: Int,
    testResults: TestResults,
    testRunFailed: Boolean,
    hits: Set<Int>,
    log: String,
): TestExecution {
    val (tests, failedTests, _) = testResults
    return when {
        exitCode == 1 && failedTests.isNotEmpty() ->
            TestExecution.Failed(log, hits, tests, KillCause.TestFailures(failedTests))
        exitCode == 1 && testRunFailed ->
            TestExecution.Failed(log, hits, tests, KillCause.TestTaskFailure)
        exitCode != 0 || failedTests.isNotEmpty() ->
            TestExecution.Error(log, "Gradle exited with $exitCode, XML reported ${failedTests.size} failures")
        tests.keys.all { it.skipped } ->
            TestExecution.Error(log, "test result XML is missing or has no executed tests")
        else -> TestExecution.Passed(log, hits, tests)
    }
}

internal fun evaluateBaseline(run: TestExecution, manifestIds: Set<Int>, sitesUnchanged: Boolean): BaselineResult = when (run) {
    is TestExecution.Passed -> when {
        !sitesUnchanged -> BaselineResult.Error("mutation sites changed during the baseline", run.log)
        !manifestIds.containsAll(run.hits) ->
            BaselineResult.Error("baseline recorded hit IDs absent from manifest", run.log)
        else -> BaselineResult.Passed(run.log, run.tests, run.hits)
    }
    is TestExecution.Failed -> BaselineResult.Error(
        testTaskFailureReason(run.cause) ?: "baseline tests failed",
        run.log,
        failedTestNames(run.cause),
    )
    is TestExecution.Error -> BaselineResult.Error(run.reason, run.log)
    is TestExecution.Timeout -> BaselineResult.Timeout(run.log, run.timeoutSeconds)
}

/** Combines the parts of one test run. Only the last part can have failed. */
internal fun combineParts(parts: List<TestExecution>): TestExecution {
    val passed = parts.dropLast(1).filterIsInstance<TestExecution.Passed>()
    val hits = passed.flatMap { it.hits }.toSet()
    fun allTests(tests: Map<TestCase, Int>) = (passed.map { it.tests } + tests).flatMap { it.entries }
        .groupingBy { it.key }.fold(0) { count, entry -> count + entry.value }
    return when (val last = parts.last()) {
        is TestExecution.Passed -> last.copy(hits = last.hits + hits, tests = allTests(last.tests))
        is TestExecution.Failed -> last.copy(hits = last.hits + hits, tests = allTests(last.tests))
        // A mutant that only an earlier part reached did not cause the timeout
        is TestExecution.Timeout, is TestExecution.Error -> last
    }
}

/** Combines the baselines of workers that ran at the same time. */
internal fun combineBaselines(results: List<BaselineResult>): BaselineResult {
    val passed = results.filterIsInstance<BaselineResult.Passed>()
    val failure = results.firstOrNull { it !is BaselineResult.Passed }
    return when {
        failure is BaselineResult.Error && passed.isNotEmpty() ->
            failure.copy(reason = "${failure.reason} in one of ${results.size} workers")
        failure != null -> failure
        passed.any { it.tests != passed.first().tests } ->
            BaselineResult.Error("test inventory differs between the workers", passed.first().log)
        else -> passed.first().copy(hits = passed.flatMapTo(mutableSetOf()) { it.hits })
    }
}

/** A failure in the first part of the tests skips the classes in [slowTests]. */
internal fun evaluateMutant(
    run: TestExecution,
    baseline: BaselineResult.Passed,
    activeId: Int,
    sitesUnchanged: Boolean,
    slowTests: Set<String> = emptySet(),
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
            val inventoryChanged = unexpectedHit == null && run.tests != baseline.tests &&
                run.tests != baseline.tests.filterKeys { it.className !in slowTests }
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
