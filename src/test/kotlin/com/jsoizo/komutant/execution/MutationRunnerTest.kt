package com.jsoizo.komutant.execution

import com.jsoizo.komutant.configuration.ChangedLines
import com.jsoizo.komutant.configuration.MutationFilters
import com.jsoizo.komutant.configuration.MutationTarget
import com.jsoizo.komutant.configuration.RunPolicy
import com.jsoizo.komutant.configuration.WHOLE_FILE
import com.jsoizo.komutant.process.ACTIVE_ID_ENV
import com.jsoizo.komutant.process.HITS_ENV
import com.jsoizo.komutant.protocol.BaselineRecording
import com.jsoizo.komutant.protocol.INVOCATION_DIR_PROPERTY
import com.jsoizo.komutant.protocol.InvocationFiles
import com.jsoizo.komutant.protocol.RunMode
import com.jsoizo.komutant.protocol.TimeLimit
import com.jsoizo.komutant.protocol.WorkerInvocation
import com.jsoizo.komutant.protocol.WorkerSettings
import com.jsoizo.komutant.report.BaselineStatus
import com.jsoizo.komutant.report.MutantStatus
import com.jsoizo.komutant.report.ReportBaseline
import com.jsoizo.komutant.report.ReportManifestError
import com.jsoizo.komutant.report.ReportTarget
import com.jsoizo.komutant.report.headline
import com.jsoizo.komutant.report.toReport
import com.jsoizo.komutant.report.warnings
import com.jsoizo.komutant.result.BaselineResult
import com.jsoizo.komutant.result.KillCause
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.Reason
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetPlan
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.result.TestTime
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.io.TempDir

class MutationRunnerTest {
    @TempDir lateinit var directory: File

    @Test
    fun runsOnlyCoveredMutantsAndKeepsTheirLogs() {
        val report = runTarget().loadedReport()

        assertEquals(BaselineStatus.PASSED, report.baseline.status)
        assertEquals(listOf(1 to "a <= b", 2 to "false", 3 to "c <= d"), report.mutants.map { it.id to it.replacement })
        assertEquals(listOf("Boundary.equal"), report.mutants.first().failedTests)
        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals(listOf("../shared/Linked.kt"), report.skippedSources)
        assertEquals(listOf("build", "0", "1", "2", "0"), invocations())
        assertTrue(
            directory
                .resolve("output")
                .resolve(requireNotNull(report.mutants[0].log))
                .readText()
                .contains("ACTIVE_ID=1"),
        )
        assertEquals(
            setOf("build.log", "baseline.log", "1.log", "2.log", "final-baseline.log"),
            directory.resolve("output/jvm").list().orEmpty().toSet(),
        )
        assertTrue(
            listOf("baseline", "1", "2", "final-baseline").all { name ->
                "RECORD_TIMES=false" in directory.resolve("output/jvm/$name.log").readLines()
            },
        )
    }

    @Test
    fun retriesUnverifiedSelectionOnceAndKeepsBothLogs() {
        val report =
            runner(
                    listOf("ok", "selection", "fail+selection", "pass+selection", "pass+selection"),
                    selectRelevantTests = true,
                )
                .run()
                .toReport()

        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals(listOf("build", "0", "1-selected", "1", "2", "0"), invocations())
        assertEquals("jvm/1.log", report.mutants.first().log)
        assertTrue(directory.resolve("output/jvm/1-selected.log").isFile)
        assertEquals(listOf("sample.Boundary.equal"), report.mutants.first().failedTests)
    }

    @Test
    fun confirmsASurvivingSelectionWithTheFullSuite() {
        val report =
            runner(
                    listOf("ok", "selection", "fail+selection+selectedPass", "pass+selection", "pass+selection"),
                    selectRelevantTests = true,
                )
                .run()
                .toReport()

        assertEquals(MutantStatus.KILLED, report.mutants.first().status)
        assertEquals(listOf("sample.Boundary.equal"), report.mutants.first().failedTests)
        assertEquals(listOf("build", "0", "1-selected", "1", "2", "0"), invocations())
    }

    @Test
    fun keepsASelectedTimeoutThatReachedTheMutant() {
        val report =
            runner(
                    listOf("ok", "selection", "fail+selection+selectedHang", "pass+selection", "pass+selection"),
                    timeout = 3,
                    selectRelevantTests = true,
                )
                .run()
                .toReport()

        // The full suite would fail on this mutant, so a timeout still detects it.
        assertEquals(MutantStatus.TIMEOUT, report.mutants.first().status)
        assertEquals(listOf("build", "0", "1-selected", "2", "0"), invocations())
        assertEquals("jvm/1-selected.log", report.mutants.first().log)
    }

    @Test
    fun retriesASelectedTimeoutThatDidNotReachTheMutant() {
        val report =
            runner(
                    listOf(
                        "ok",
                        "selection",
                        "fail+selection+selectedHang+selectedNoHit",
                        "pass+selection",
                        "pass+selection",
                    ),
                    timeout = 3,
                    selectRelevantTests = true,
                )
                .run()
                .toReport()

        assertEquals(MutantStatus.KILLED, report.mutants.first().status)
        assertEquals(listOf("build", "0", "1-selected", "1", "2", "0"), invocations())
        assertEquals("jvm/1.log", report.mutants.first().log)
    }

    @Test
    fun refusesToRetrySelectionWithForeignHitsEvenWithoutXml() {
        val result =
            assertIs<TargetResult.ManifestLoaded>(
                runner(
                        listOf("ok", "selection", "selectedForeignHit", "pass+selection", "pass+selection"),
                        selectRelevantTests = true,
                    )
                    .run(),
            )

        val error = assertIs<MutantOutcome.Error>(result.mutants.first().outcome)
        assertEquals(listOf("build", "0", "1-selected", "2"), invocations())
        assertEquals("jvm/1-selected.log", error.log)
        assertEquals(listOf(Reason.NoExecutedTests, Reason.UnexpectedHits(1, setOf(999))), error.reasons)
    }

    @Test
    fun runsOnlyMutantsInChangedFilesButKeepsTheHitsOfOthers() {
        val result =
            runTarget(build = "twoFiles", second = "fail", changedLines = wholeFiles("Logic.kt", "Unrelated.kt"))
        val report = result.loadedReport()

        assertEquals(BaselineStatus.PASSED, report.baseline.status)
        assertEquals(
            listOf(2 to MutantStatus.KILLED, 3 to MutantStatus.NO_COVERAGE),
            report.mutants.map { it.id to it.status },
        )
        assertEquals(listOf("build", "0", "2", "0"), invocations())
        assertFalse(result.failed)
    }

    @Test
    fun plansAndRunsOnlyMutantsThatOverlapTheChangedLines() {
        for ((changed, selected) in
            listOf(1..1 to listOf(1, 2), 2..2 to listOf(2), 2..3 to listOf(2, 3), 4..9 to emptyList())) {
            val changedLines = lines("Logic.kt", changed)
            directory.resolve("invocations.txt").delete()
            val plan =
                assertIs<TargetPlan.Executable>(
                    runner(listOf("ok", "pass", "fail", "fail", "pass"), changedLines = changedLines).plan(),
                )
            assertEquals(selected, plan.mutations.keys.toList(), "$changed")

            directory.resolve("invocations.txt").delete()
            val report = runTarget(second = "fail", changedLines = changedLines).loadedReport()
            assertEquals(selected, report.mutants.map { it.id }, "$changed")
        }
    }

    @Test
    fun plansTheCoveredMutantsWithoutTestingThem() {
        for ((changedLines, covered) in listOf(null to listOf(1, 2), wholeFiles("Logic.kt") to listOf(2))) {
            directory.resolve("invocations.txt").delete()
            val runner = runner(listOf("twoFiles", "pass", "fail", "fail", "pass"), changedLines = changedLines)

            val plan = assertIs<TargetPlan.Executable>(runner.plan())

            assertEquals(listOf(TestTime("Boundary.equal", 42)), plan.testTimes)
            assertEquals(covered, plan.mutationsToRun.keys.toList())
            assertEquals(listOf("build", "0"), invocations())
        }
    }

    @Test
    fun plansNoRunAfterAFailedBaseline() {
        val plan = assertIs<TargetPlan.BaselineFailed>(runner(listOf("ok", "fail", "fail", "pass", "pass")).plan())

        val reason = assertIs<BaselineResult.Error>(plan.baseline).reason
        assertEquals(Reason.BaselineTestsFailed(KillCause.TestFailures("Boundary.equal")), reason)
        assertEquals(listOf("build", "0"), invocations())
    }

    @Test
    fun recordsTimingsEvenWhenTheOldTimingPathIsBlocked() {
        val path = directory.resolve("mutation/jvm-test-times.json")
        path.mkdirs()
        path.resolve("keep").writeText("unrelated")

        val plan = assertIs<TargetPlan.Executable>(runner(listOf("ok", "pass", "fail", "pass", "pass")).plan())

        assertEquals(listOf(1, 2), plan.mutationsToRun.keys.toList())
        assertEquals(listOf(TestTime("Boundary.equal", 42)), plan.testTimes)
        assertEquals("unrelated", path.resolve("keep").readText())
    }

    @Test
    fun plansCoveredMutantsWhenTimingDataIsUnavailable() {
        for (behavior in listOf("missingTimes", "unreadableTimes")) {
            directory.resolve("invocations.txt").delete()
            val plan = assertIs<TargetPlan.Executable>(runner(listOf("ok", behavior, "fail", "pass", "pass")).plan())

            assertEquals(listOf(1, 2), plan.mutationsToRun.keys.toList())
            assertEquals(emptyList(), plan.testTimes)
        }
    }

    @Test
    fun warnsOnceAboutSkippedMutationsOnTheChangedLines() {
        fun warnings(changedLines: ChangedLines?, run: (MutationRunner) -> Unit): List<String> {
            directory.resolve("invocations.txt").delete()
            return buildList {
                run(
                    runner(
                        listOf("skippedMutation", "pass", "pass", "pass", "pass"),
                        changedLines = changedLines,
                        warn = ::add,
                    ),
                )
            }
        }

        assertTrue(warnings(changedLines = null) { it.run() }.single().endsWith(": Logic.kt:3:9"))
        assertTrue(warnings(lines("Logic.kt", 3..3)) { it.plan() }.single().endsWith(": Logic.kt:3:9"))
        assertEquals(emptyList(), warnings(lines("Logic.kt", 1..2)) { it.plan() })
        assertEquals(emptyList(), warnings(wholeFiles("Price.kt")) { it.plan() })
    }

    @Test
    fun countsSuppressedMutantsOnTheChangedLines() {
        fun counts(baseline: String, changedLines: ChangedLines?): List<Int> =
            listOf(MutationRunner::plan, MutationRunner::run).map { start ->
                directory.resolve("invocations.txt").delete()
                val behaviors = listOf("suppressedMutations", baseline, "pass", "pass", "pass")
                val outcome = start(runner(behaviors, changedLines = changedLines))
                assertIs<TargetOutcome.ManifestLoaded>(outcome).suppressedCount
            }

        assertEquals(listOf(3, 3), counts("pass", changedLines = null))
        assertEquals(listOf(2, 2), counts("pass", wholeFiles("Logic.kt")))
        assertEquals(listOf(1, 1), counts("pass", lines("Logic.kt", 8..9)))
        assertEquals(listOf(1, 1), counts("fail", wholeFiles("Price.kt")))
        assertEquals(listOf(0, 0), counts("pass", wholeFiles("Audit.kt")))
    }

    @Test
    fun runsTheBaselineEvenIfNoChangedFileHasMutants() {
        for ((baseline, failed) in listOf("pass" to false, "fail" to true)) {
            directory.resolve("invocations.txt").delete()
            val result = runTarget(baseline = baseline, changedLines = wholeFiles("Unrelated.kt"))

            assertEquals(emptyList(), result.toReport().mutants, baseline)
            assertEquals(listOf("build", "0"), invocations(), baseline)
            assertEquals(failed, result.failed, baseline)
        }
    }

    @Test
    fun rejectsLinkedLogDirectoryBeforePreparation() {
        val outside = directory.resolve("outside").apply { mkdirs() }
        val log = outside.resolve("build.log").apply { writeText("e: keep") }
        val output = directory.resolve("output").apply { mkdirs() }
        Files.createSymbolicLink(output.resolve("jvm").toPath(), outside.toPath())

        val result = runTarget()

        assertEquals("e: keep", log.readText())
        assertEquals(emptyList(), assertIs<TargetOutcome.ManifestUnavailable>(result).buildErrors)
        assertFalse(directory.resolve("invocations.txt").exists())
    }

    @Test
    fun rejectsLinkedMutantLogAndContinuesWithTheNextMutant() {
        val outside = directory.resolve("outside.log").apply { writeText("keep") }
        val logs = directory.resolve("output/jvm").apply { mkdirs() }
        Files.createSymbolicLink(logs.resolve("1.log").toPath(), outside.toPath())

        val report = runTarget().toReport()

        assertEquals("keep", outside.readText())
        assertEquals(MutantStatus.ERROR, report.mutants[0].status)
        assertEquals(MutantStatus.SURVIVED, report.mutants[1].status)
        assertEquals(listOf("build", "0", "2"), invocations())
    }

    @Test
    fun preservesFilesOutsideTheHitsDirectoryDuringCleanup() {
        val sentinel = directory.resolve("sentinel/keep.txt")
        sentinel.parentFile.mkdirs()
        sentinel.writeText("keep")

        val report = runTarget(first = "symlinkHit").toReport()

        assertEquals(MutantStatus.ERROR, report.mutants.first().status)
        assertEquals("Unexpected file in the hits directory: link", report.mutants.first().reason)
        assertEquals("keep", sentinel.readText())
    }

    @Test
    fun failsIfTheTestsNoLongerPassWithoutAMutationAtTheEnd() {
        val result = runTarget(finalBaseline = "fail")
        val report = result.loadedReport()

        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals(
            ReportBaseline(
                BaselineStatus.ERROR,
                "baseline tests failed",
                "jvm/final-baseline.log",
                listOf("Boundary.equal"),
            ),
            report.finalBaseline,
        )
        assertTrue(result.failed)
        assertTrue("KILLED and TIMEOUT results can be wrong" in result.warnings("jvm").first())
    }

    @Test
    fun repeatsTheBaselineOnlyIfAMutantWasDetected() {
        val result = runTarget(first = "pass", finalBaseline = "fail")

        assertNull(result.loadedReport().finalBaseline)
        assertEquals(listOf("build", "0", "1", "2"), invocations())
        assertFalse(result.failed)
    }

    @Test
    fun countsTimeoutAsDetectedOnlyWhenTheMutantWasReached() {
        val result = runTarget(first = "hang", second = "hang+noHit", timeout = 3)
        val report = result.toReport()

        assertEquals(
            listOf(MutantStatus.TIMEOUT, MutantStatus.ERROR, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals("Gradle exceeded 3s", report.mutants[0].reason)
        assertEquals("Gradle exceeded 3s; expected hit for 2, found []", report.mutants[1].reason)
        assertEquals(listOf("build", "0", "1", "2", "0"), invocations())
        ProcessHandle.current().children().forEach { it.onExit().get(5, TimeUnit.SECONDS) }
        assertTrue(result.failed)
        assertFalse(assertIs<TargetResult.ManifestLoaded>(result).let { it.copy(mutants = it.mutants.take(1)) }.failed)
    }

    @Test
    fun rejectsUnexpectedHitsAfterATimeout() {
        val result = runTarget(first = "hang+extraHit", timeout = 3)
        val mutant = result.toReport().mutants.first()

        assertEquals(MutantStatus.ERROR, mutant.status)
        assertEquals("Gradle exceeded 3s; expected hit for 1, found [1, 999]", mutant.reason)
        assertTrue(result.failed)
    }

    @Test
    fun reportsErrorsWhenTheMutantListChangesAfterTheBaseline() {
        for (change in listOf("editSource", "deleteManifest")) {
            val result = runTarget(first = "fail+$change", second = "pass")
            val report = result.toReport()

            assertEquals(
                listOf(MutantStatus.ERROR, MutantStatus.ERROR, MutantStatus.NO_COVERAGE),
                report.mutants.map { it.status },
                change,
            )
            assertEquals(
                List(2) { "mutant list changed after the baseline" },
                report.mutants.take(2).map { it.reason },
                change,
            )
            assertTrue(result.failed, change)
        }
    }

    @Test
    fun rejectsABaselineDuringWhichTheMutantListChanges() {
        for (change in listOf("editSource", "deleteManifest")) {
            directory.resolve("invocations.txt").delete()
            val report = runTarget(baseline = change).loadedReport()

            assertEquals("mutant list changed during the baseline", report.baseline.reason, change)
            assertMutantsBlockedByBaseline(report)
        }
    }

    @Test
    fun stopsTestProcessThatOutlivesGradleAfterATimeout() {
        val report = runTarget(first = "detachedTest+hang+noHit", timeout = 3).toReport()

        assertEquals("Gradle exceeded 3s; expected hit for 1, found []", report.mutants.first().reason)
        assertDetachedProcessStopped()
    }

    @Test
    fun stopsTestProcessWithAReplacedEnvironmentAfterATimeout() {
        runTarget(first = "detachedTest+replacedEnvironment+hang", timeout = 3)

        assertDetachedProcessStopped()
    }

    @Test
    fun stopsTheDaemonOfACommandLineBuildAfterATimeout() {
        runTarget(first = "daemon+hang", timeout = 3)

        assertDetachedProcessStopped()
    }

    @Test
    fun stopsTestProcessThatOutlivesGradleAfterAnInterruption() {
        val outcome = CompletableFuture<Result<TargetResult>>()
        val runner = thread { outcome.complete(runCatching { runTarget(first = "detachedTest+hang", timeout = 60) }) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!detachedPid.exists() && runner.isAlive && System.nanoTime() < deadline) Thread.sleep(50)
        runner.interrupt()

        assertIs<InterruptedException>(outcome.get(30, TimeUnit.SECONDS).exceptionOrNull())
        assertDetachedProcessStopped()
    }

    @Test
    fun keepsUnrelatedProcessFromTheWorkDirectoryAfterATimeout() {
        // macOS kills copies of system binaries such as sleep, but not a copy of the JDK launcher
        val javaHome = File(System.getProperty("java.home"))
        val executable = javaHome.resolve("bin/java").copyTo(directory.resolve("jdk/bin/java"))
        executable.setExecutable(true)
        Files.createSymbolicLink(directory.resolve("jdk/lib").toPath(), javaHome.resolve("lib").toPath())
        val started = directory.resolve("unrelated.pid")
        val builder =
            ProcessBuilder(
                    executable.path,
                    "-cp",
                    System.getProperty("java.class.path"),
                    DetachedTestProcess::class.java.name,
                    started.path,
                )
                .redirectErrorStream(true)
                .redirectOutput(directory.resolve("unrelated.log"))
        builder.environment()[HITS_ENV] = directory.resolve("hits-of-another-run").path
        val process = builder.start()
        try {
            while (!started.exists() && process.isAlive) Thread.sleep(50)
            val report = runTarget(first = "hang", timeout = 3).toReport()

            assertEquals(MutantStatus.TIMEOUT, report.mutants.first().status)
            assertFalse(process.waitFor(1, TimeUnit.SECONDS), "The timeout stopped an unrelated process")
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    @Test
    fun failFastAppliesOnlyToMutantsAndDoesNotReportMissingTests() {
        val report = runTarget(first = "fail+otherTest", second = "otherTest", failFast = true).toReport()

        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals(listOf(null, "test inventory differs from baseline"), report.mutants.take(2).map { it.reason })
        val passedValues =
            listOf("baseline", "1", "2").map { log ->
                directory.resolve("output/jvm/$log.log").readLines().single { "FAIL_FAST=" in it }
            }
        assertEquals(listOf("FAIL_FAST=false", "FAIL_FAST=true", "FAIL_FAST=true"), passedValues)
    }

    @Test
    fun countsTestProcessCrashAsKilled() {
        val result = runTarget(first = "crash", second = "crash+noXml")
        val report = result.toReport()

        val reason = "test task failed without reporting a failed test; test inventory differs from baseline"
        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.KILLED, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals(listOf(reason, reason), report.mutants.take(2).map { it.reason })
        assertFalse(result.failed)
    }

    @Test
    fun reportsTaskFailureAfterPassingTestsAsAnError() {
        val result = runTarget(first = "crash", second = "postTestFails")
        val report = result.toReport()

        assertEquals(
            listOf(MutantStatus.KILLED, MutantStatus.ERROR, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertEquals("Gradle exited with 1, XML reported 0 failures", report.mutants[1].reason)
        assertTrue(result.failed)
    }

    @Test
    fun rejectsMalformedTestResultsEvenAfterACrash() {
        val report = runTarget(first = "crash+brokenXml", second = "brokenXml").toReport()

        assertEquals(
            listOf(MutantStatus.ERROR, MutantStatus.ERROR, MutantStatus.NO_COVERAGE),
            report.mutants.map { it.status },
        )
        assertTrue(report.mutants.take(2).none { it.reason.isNullOrEmpty() })
    }

    @Test
    fun failedBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "fail").loadedReport()

        assertEquals(BaselineStatus.ERROR, report.baseline.status)
        assertEquals("baseline tests failed", report.baseline.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun timedOutBaselineBlocksMutantRuns() {
        val result = runTarget(baseline = "hang", baselineTimeout = 1)
        val report = result.loadedReport()

        val reason = "Gradle exceeded 1s; if the tests need more time, increase baselineTimeoutSeconds"
        assertEquals(BaselineStatus.TIMEOUT, report.baseline.status)
        assertEquals(reason, report.baseline.reason)
        assertEquals("jvm baseline: TIMEOUT ($reason)", result.headline("jvm"))
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun timeLimitForMutantsDoesNotLimitTheBaseline() {
        val report = runTarget(baseline = "slow+noHit", timeout = 1).loadedReport()

        assertEquals(BaselineStatus.PASSED, report.baseline.status)
    }

    @Test
    fun failedPreparationBlocksTestRuns() {
        val result = assertIs<TargetOutcome.ManifestUnavailable>(runTarget(build = "fail"))
        val report = assertIs<ReportTarget.ManifestUnavailable>(result.toReport())

        val log = directory.resolve("output/jvm/build.log")
        assertEquals(
            ReportManifestError(
                "Could not load the mutation manifest because the preparation build failed.",
                "Gradle exited with 1",
                "jvm/build.log",
            ),
            report.manifestError,
        )
        assertEquals(listOf("e: file:///sample/Broken.kt:1:1 Unresolved reference 'gone'."), result.buildErrors)
        assertTrue("PREPARATION" in log.readLines())
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("build"), invocations())
    }

    @Test
    fun rejectsAnInvalidManifestBeforeRunningTests() {
        val report = assertIs<ReportTarget.ManifestUnavailable>(runTarget(build = "duplicateId").toReport())

        assertEquals(
            ReportManifestError("The mutation manifest file is invalid.", "duplicate mutant id: 1", "jvm/build.log"),
            report.manifestError,
        )
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("build"), invocations())
    }

    @Test
    fun removesStaleManifestWhenPreparationCannotStart() {
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        manifest.writeText("stale")
        val result =
            MutationRunner(
                    GradleCommand.Cli(
                        listOf(directory.resolve("missing-gradle").path),
                        workerSettings(selectRelevantTests = false),
                    ),
                    instrumentedBuild = directory,
                    output = directory.resolve("output"),
                    RunPolicy(baselineTimeoutSeconds = 10, fixedMutantTimeoutSeconds = null, failFast = false),
                    changedLines = null,
                )
                .run()

        val report = assertIs<ReportTarget.ManifestUnavailable>(result.toReport())
        assertTrue("missing-gradle" in report.manifestError.cause)
        assertTrue(report.mutants.isEmpty())
        assertFalse(manifest.exists())
    }

    @Test
    fun preparationHasNoTimeLimit() {
        assertIs<TargetResult.ManifestLoaded>(runTarget(build = "slow", baselineTimeout = 1, timeout = 1))
    }

    @Test
    fun derivesMutantTimeLimitFromBaselineDurationUnlessItIsFixed() {
        assertEquals(TimeLimit(180, 10), mutantTimeLimit(null, Duration.ZERO))
        assertEquals(TimeLimit(180, 14), mutantTimeLimit(null, 1_100.milliseconds))
        assertEquals(TimeLimit(310, 310), mutantTimeLimit(null, 100.seconds))
        assertEquals(TimeLimit(60, 60), mutantTimeLimit(60, 100.seconds))
    }

    @Test
    fun limitsMutantsByBaselineDurationWhenTimeoutIsNotSpecified() {
        val outcome =
            assertIs<TargetResult.ManifestLoaded>(runTarget(first = "hang", timeout = null)).mutants.first().outcome

        val timeout = assertIs<MutantOutcome.Timeout>(outcome)
        assertTrue(timeout.timeoutSeconds in 11..29, "Timeout was ${timeout.timeoutSeconds}s")
    }

    @Test
    fun ignoresStaleTestResults() {
        val xml = directory.resolve("test-results/jvm/TEST-Stale.xml")
        xml.parentFile.mkdirs()
        xml.writeText("""<testsuite tests="1"><testcase classname="Stale" name="stale"/></testsuite>""")
        val report = runTarget(baseline = "noXml").loadedReport()

        assertEquals(BaselineStatus.ERROR, report.baseline.status)
        assertEquals("test result XML is missing or has no executed tests", report.baseline.reason)
        assertTrue(xml.exists())
    }

    @Test
    fun ignoresLateFailuresFromAnEarlierMutant() {
        val report =
            runTarget(first = "fail+saveInvocation", second = "postTestFails+lateMarker", finalBaseline = "lateXml")
                .loadedReport()

        assertEquals(MutantStatus.KILLED, report.mutants[0].status)
        assertEquals(MutantStatus.ERROR, report.mutants[1].status)
        assertEquals("Gradle exited with 1, XML reported 0 failures", report.mutants[1].reason)
        assertEquals(BaselineStatus.PASSED, report.finalBaseline?.status)
    }

    @Test
    fun keepsMutantStatusesWhenInvocationFilesCannotBeDeleted() {
        val report = runTarget(first = "fail+undeletable", second = "hang+undeletable", timeout = 3).loadedReport()

        assertEquals(MutantStatus.KILLED, report.mutants[0].status)
        assertEquals(MutantStatus.TIMEOUT, report.mutants[1].status)
        assertEquals(BaselineStatus.PASSED, report.finalBaseline?.status)
    }

    private val detachedPid
        get() = directory.resolve("detached.pid")

    private fun assertDetachedProcessStopped() {
        ProcessHandle.of(detachedPid.readText().toLong()).ifPresent { process ->
            try {
                process.onExit().get(5, TimeUnit.SECONDS)
            } finally {
                process.destroyForcibly()
            }
        }
    }

    private fun assertMutantsBlockedByBaseline(report: ReportTarget) {
        assertEquals(
            List(3) { MutantStatus.ERROR to "baseline did not pass" },
            report.mutants.map { it.status to it.reason },
        )
        assertEquals(listOf("build", "0"), invocations())
    }

    private fun TargetResult.loadedReport(): ReportTarget.ManifestLoaded =
        assertIs<ReportTarget.ManifestLoaded>(toReport())

    private fun runTarget(
        build: String = "ok",
        baseline: String = "pass",
        first: String = "fail",
        second: String = "pass",
        finalBaseline: String = "pass",
        baselineTimeout: Int = 10,
        timeout: Int? = 10,
        failFast: Boolean = false,
        changedLines: ChangedLines? = null,
    ): TargetResult =
        runner(listOf(build, baseline, first, second, finalBaseline), baselineTimeout, timeout, failFast, changedLines)
            .run()

    private fun runner(
        behaviors: List<String>,
        baselineTimeout: Int = 10,
        timeout: Int? = 10,
        failFast: Boolean = false,
        changedLines: ChangedLines? = null,
        selectRelevantTests: Boolean = false,
        warn: (String) -> Unit = {},
    ): MutationRunner {
        val java = File(System.getProperty("java.home"), "bin/java")
        val classpath = System.getProperty("java.class.path")
        val command =
            listOf(java.path, "-cp", classpath, RunnerTestProcess::class.java.name, directory.path) + behaviors
        return MutationRunner(
            GradleCommand.Cli(command, workerSettings(selectRelevantTests)),
            instrumentedBuild = directory,
            output = directory.resolve("output"),
            RunPolicy(baselineTimeout, timeout, failFast),
            changedLines,
            warn,
        )
    }

    private fun lines(file: String, lines: IntRange) = ChangedLines(mapOf(file to listOf(lines)))

    private fun wholeFiles(vararg files: String) = ChangedLines(files.associateWith { listOf(WHOLE_FILE) })

    private fun workerSettings(selectRelevantTests: Boolean) =
        WorkerSettings(":shared", MutationTarget.Jvm("jvm", "jvmTest"), MutationFilters(), selectRelevantTests)

    private fun invocations(): List<String> = directory.resolve("invocations.txt").readLines()
}

internal object RunnerTestProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val directory = File(args[0])
        check(System.getenv(ACTIVE_ID_ENV) == null && System.getenv(HITS_ENV) == null)
        val gradleArgs = args.drop(6)
        val invocation = File(gradleArgs.single { it.startsWith("-P") }.removePrefix("-P$INVOCATION_DIR_PROPERTY="))
        when (val mode = WorkerInvocation(InvocationFiles(invocation)).configuration.mode) {
            RunMode.Preparation -> {
                check(gradleArgs.first() == ":shared:buildMutationTests" && !invocation.resolve("hits").exists())
                println("PREPARATION")
                build(directory, args[1])
            }
            is RunMode.Tests -> {
                check(gradleArgs.first() == ":shared:jvmTest")
                val activeId = if (mode is RunMode.Mutant) "${mode.id}" else "0"
                println("ACTIVE_ID=$activeId")
                println("FAIL_FAST=${mode.failFast}")
                val selected = gradleArgs.drop(2).filterNot { it.startsWith("-P") }
                check(gradleArgs[1] == "--rerun")
                check(selected.isNotEmpty() == (mode is RunMode.Mutant && mode.testClasses != null))
                if (selected.isNotEmpty()) {
                    check(selected == listOf("--tests", "sample.Boundary"))
                    directory.resolve("invocations.txt").appendText("$activeId-selected\n")
                    val behavior = args[behaviorIndex(directory, activeId)]
                    if ("selectedPass" in behavior) {
                        invocation.resolve("hits/$activeId").createNewFile()
                        invocation.resolve("test-results/TEST-Boundary.xml").apply {
                            parentFile.mkdirs()
                            writeText(
                                """
                                <testsuite tests="2" skipped="1">
                                    <testcase classname="sample.Boundary" name="equal"/>
                                    <testcase classname="sample.Boundary" name="skipped"><skipped/></testcase>
                                </testsuite>
                                """
                                    .trimIndent(),
                            )
                        }
                    }
                    if (behavior == "selectedForeignHit") invocation.resolve("hits/999").createNewFile()
                    if ("selectedHang" in behavior) {
                        if ("selectedNoHit" !in behavior) invocation.resolve("hits/$activeId").createNewFile()
                        Thread.sleep(30_000)
                    }
                    return
                }
                val recordTimes = mode is RunMode.Baseline && mode.recording == BaselineRecording.TEST_TIMES
                println("RECORD_TIMES=$recordTimes")
                val behavior = args[behaviorIndex(directory, activeId)].split('+').toSet()
                if (recordTimes && "missingTimes" !in behavior) {
                    val testTimes = invocation.resolve("test-times.json")
                    if ("unreadableTimes" in behavior) testTimes.mkdir()
                    else testTimes.writeText("""[{"test":"Boundary.equal","milliseconds":42}]""")
                }
                test(directory, invocation, activeId, behavior)
            }
        }
    }

    private fun behaviorIndex(directory: File, activeId: String): Int {
        val isFinalBaseline = activeId == "0" && "0" in directory.resolve("invocations.txt").readLines()
        return if (isFinalBaseline) 5 else 2 + activeId.toInt()
    }

    private fun build(directory: File, behavior: String) {
        directory.resolve("invocations.txt").appendText("build\n")
        if (behavior == "fail") {
            System.err.println("e: file:///sample/Broken.kt:1:1 Unresolved reference 'gone'.")
            exitProcess(1)
        }
        if (behavior == "slow") Thread.sleep(1_500)
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        val records =
            """
            {"skippedSources":["../shared/Linked.kt"],"mutations":[
                {"id":3,"mutation":{"file":"Logic.kt","line":3,"column":5,"endLine":3,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"c < d","replacement":"c <= d"}},
                {"id":1,"mutation":{"file":"Logic.kt","line":1,"column":5,"endLine":1,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"a < b","replacement":"a <= b"}},
                {"id":2,"mutation":{"file":"Logic.kt","line":1,"column":5,"endLine":2,"endColumn":4,
                 "mutatorName":"ConditionalExpression","original":"a < b\n+ c","replacement":"false"}}
            ]}
            """
                .trimIndent()
        manifest.writeText(
            when (behavior) {
                "duplicateId" -> records.replaceFirst("\"id\":3", "\"id\":1")
                "twoFiles" ->
                    records.replaceFirst(
                        "\"id\":1,\"mutation\":{\"file\":\"Logic.kt\"",
                        "\"id\":1,\"mutation\":{\"file\":\"Price.kt\"",
                    )
                "skippedMutation" ->
                    records.replaceFirst("{", """{"skippedMutations":[{"file":"Logic.kt","line":3,"column":9}],""")
                "suppressedMutations" ->
                    records.replaceFirst(
                        "{",
                        listOf("Logic.kt" to 7, "Logic.kt" to 9, "Price.kt" to 1).joinToString(
                            ",",
                            """{"suppressedMutations":[""",
                            "],",
                        ) { (file, line) ->
                            """{"file":"$file","line":$line,"column":5,"endLine":$line,"endColumn":10,""" +
                                """"mutatorName":"EqualityOperator","original":"a < b","replacement":"a <= b"}"""
                        },
                    )
                else -> records
            },
        )
    }

    private fun test(directory: File, invocation: File, activeId: String, behavior: Set<String>) {
        directory.resolve("invocations.txt").appendText("$activeId\n")
        val hitDirectory = invocation.resolve("hits")
        if ("slow" in behavior) Thread.sleep(1_500)
        val hits =
            when {
                "noHit" in behavior -> emptyList()
                activeId == "0" -> listOf("1", "2")
                else -> listOf(activeId)
            }
        hits.forEach { hitDirectory.resolve(it).createNewFile() }
        if ("extraHit" in behavior) hitDirectory.resolve("999").createNewFile()
        if ("symlinkHit" in behavior) {
            Files.createSymbolicLink(hitDirectory.resolve("link").toPath(), directory.resolve("sentinel").toPath())
        }
        if ("editSource" in behavior) {
            val manifest = directory.resolve("mutation/jvm.json")
            manifest.writeText(manifest.readText().replace("a < b", "b < a"))
        }
        if ("deleteManifest" in behavior) directory.resolve("mutation/jvm.json").delete()
        if ("detachedTest" in behavior) startDetachedTest(directory, hitDirectory, "replacedEnvironment" in behavior)
        if ("daemon" in behavior) {
            startDetachedTest(directory, hitDirectory = null, replacedEnvironment = false)
            invocation.resolve("daemon.pid").writeText(directory.resolve("detached.pid").readText())
        }
        if ("undeletable" in behavior) {
            val locked = invocation.resolve("locked")
            locked.resolve("file").apply { parentFile.mkdir() }.createNewFile()
            check(locked.setWritable(false))
        }
        if ("hang" in behavior) Thread.sleep(30_000)

        val failed = "fail" in behavior
        val crashed = "crash" in behavior
        val result = if (failed) "<failure/>" else if (crashed) "<skipped/>" else ""
        val testClass = if ("selection" in behavior) "sample.Boundary" else "Boundary"
        val document =
            """<testsuite tests="2" failures="${if (failed) 1 else 0}" skipped="${if (crashed) 2 else 1}" errors="0">
                <testcase classname="$testClass" name="${if ("otherTest" in behavior) "different" else "equal"}">
                    $result
                    <system-out>MUTATION_HIT 3</system-out>
                </testcase>
                <testcase classname="$testClass" name="skipped"><skipped/></testcase>
                <system-out>MUTATION_HIT 3</system-out>
            </testsuite>"""
        if ("noXml" !in behavior) {
            val xml = invocation.resolve("test-results/TEST-Boundary.xml")
            xml.parentFile.mkdirs()
            xml.writeText(if ("brokenXml" in behavior) document.removeSuffix("</testsuite>") else document)
            if ("selection" in behavior) {
                xml.resolveSibling("TEST-Other.xml")
                    .writeText(
                        """<testsuite tests="1"><testcase classname="sample.Other" name="other"/></testsuite>""",
                    )
                if (activeId == "0") {
                    invocation
                        .resolve("test-hits/fork-1.log")
                        .apply { parentFile.mkdir() }
                        .writeText("1\tsample.Boundary\t\n2\tsample.Boundary\t\n")
                    invocation.resolve("test-hits/fork-2.log").writeText("2\t\t\n")
                }
            }
        }
        if (failed || crashed) invocation.resolve("test-run-failed").createNewFile()
        val earlierInvocation = directory.resolve("earlier-invocation.txt")
        if ("saveInvocation" in behavior) earlierInvocation.writeText(invocation.path)
        if ("lateMarker" in behavior) {
            val marker = File(earlierInvocation.readText(), "test-run-failed")
            marker.parentFile.mkdirs()
            marker.createNewFile()
        }
        if ("lateXml" in behavior) {
            val xml = File(earlierInvocation.readText(), "test-results/TEST-LateFailure.xml")
            xml.parentFile.mkdirs()
            xml.writeText(
                """<testsuite tests="1" failures="1"><testcase classname="Boundary" name="late"><failure/></testcase></testsuite>""",
            )
        }
        if (failed || crashed || "postTestFails" in behavior) exitProcess(1)
    }

    private fun startDetachedTest(directory: File, hitDirectory: File?, replacedEnvironment: Boolean) {
        val java = File(System.getProperty("java.home"), "bin/java")
        val started = directory.resolve("detached.pid")
        val classpath = System.getProperty("java.class.path")
        val property = if (replacedEnvironment) "'-D$HITS_ENV=${hitDirectory?.path}'" else ""
        // The shell exits at once, so the test is not a descendant of this process, as with a Gradle daemon
        val script =
            "'${java.path}' $property -cp '$classpath' ${DetachedTestProcess::class.java.name} '${started.path}' >/dev/null 2>&1 &"
        val builder = ProcessBuilder("sh", "-c", script)
        if (!replacedEnvironment && hitDirectory != null) builder.environment()[HITS_ENV] = hitDirectory.path
        builder.start().waitFor()
        while (!started.exists()) Thread.sleep(50)
    }
}

internal object DetachedTestProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val written = File("${args[0]}.tmp")
        written.writeText(ProcessHandle.current().pid().toString())
        written.renameTo(File(args[0]))
        Thread.sleep(60_000)
    }
}
