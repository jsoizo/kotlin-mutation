package com.jsoizo.mutation

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MutationRunnerTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun runsOnlyCoveredMutantsAndKeepsTheirLogs() {
        val report = runTarget().toReport()

        assertEquals(ReportStatus.PASSED, report.baseline?.status)
        assertEquals(listOf(1, 2, 3), report.mutants.map { it.id })
        assertEquals(listOf("Boundary.equal"), report.mutants.first().failedTests)
        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("../shared/Linked.kt"), report.skippedSources)
        assertEquals(listOf("build", "0", "1", "2"), invocations())
        assertTrue(directory.resolve("output").resolve(requireNotNull(report.mutants[0].log)).readText().contains("ran 1"))
        assertFalse(directory.resolve("output/jvm/3.log").exists())
    }

    @Test
    fun carriesMutationDetailsForMutantsAtTheSamePosition() {
        val mutants = runTarget().toReport().mutants

        assertEquals(
            listOf(
                ReportMutant(
                    1, "Logic.kt", 1, 5, 1, 10, "EqualityOperator", "a < b", "a <= b", ReportStatus.KILLED,
                    log = mutants[0].log, failedTests = listOf("Boundary.equal"),
                ),
                ReportMutant(2, "Logic.kt", 1, 5, 2, 4, "BlockStatement", "a < b\n+ c", "", ReportStatus.SURVIVED, log = mutants[1].log),
            ),
            mutants.take(2),
        )
    }

    @Test
    fun rejectsManifestRecordsMissingAMutationField() {
        for (field in listOf("endLine", "endColumn", "mutatorName", "original", "replacement")) {
            val report = runTarget(build = "missing:$field").toReport()

            assertNull(report.baseline, field)
            val error = assertNotNull(report.manifestError, field)
            assertEquals("The mutation manifest file is invalid.", error.summary, field)
            assertTrue(field in error.cause, error.cause)
            assertTrue(report.mutants.isEmpty(), field)
        }
    }

    @Test
    fun countsTimeoutAsDetectedOnlyWhenTheMutantWasReached() {
        val result = runTarget(first = "hang", second = "hang+noHit", timeout = 3)
        val report = result.toReport()

        assertEquals(listOf(ReportStatus.TIMEOUT, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("tests exceeded 3s", report.mutants[0].reason)
        assertEquals("tests exceeded 3s; expected hit for 2, found []", report.mutants[1].reason)
        assertTrue(result.failed)
        assertFalse(assertIs<TargetResult.ManifestLoaded>(result).let { it.copy(mutants = it.mutants.take(1)) }.failed)
    }

    @Test
    fun rejectsVerdictsAfterMutationSitesChange() {
        for (change in listOf("editSource", "deleteManifest")) {
            val result = runTarget(first = "fail+$change", second = "pass")
            val report = result.toReport()

            assertEquals(listOf(ReportStatus.ERROR, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status }, change)
            assertEquals(
                List(2) { "mutation sites changed after the baseline" }, report.mutants.take(2).map { it.reason }, change,
            )
            assertTrue(result.failed, change)
        }
    }

    @Test
    fun rejectsABaselineDuringWhichMutationSitesChange() {
        for (change in listOf("editSource", "deleteManifest")) {
            directory.resolve("invocations.txt").delete()
            val report = runTarget(baseline = change).toReport()

            assertEquals("mutation sites changed during the baseline", report.baseline?.reason, change)
            assertMutantsBlockedByBaseline(report)
        }
    }

    @Test
    fun stopsTestProcessThatOutlivesAStuckBuild() {
        val report = runTarget(first = "detachedTest+stuck+noHit", timeout = 3).toReport()

        assertEquals("tests exceeded 3s; expected hit for 1, found []", report.mutants.first().reason)
        assertDetachedTestStopped()
    }

    @Test
    fun stopsTestProcessWithAReplacedEnvironmentAfterATimeout() {
        runTarget(first = "detachedTest+replacedEnvironment+stuck", timeout = 3)

        assertDetachedTestStopped()
    }

    @Test
    fun stopsTestProcessThatOutlivesGradleAfterAnInterruption() {
        val outcome = CompletableFuture<Result<TargetResult>>()
        val runner = thread { outcome.complete(runCatching { runTarget(first = "detachedTest+stuck", timeout = 60) }) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!detachedPid.exists() && runner.isAlive && System.nanoTime() < deadline) Thread.sleep(50)
        runner.interrupt()

        assertIs<InterruptedException>(outcome.get(30, TimeUnit.SECONDS).exceptionOrNull())
        assertDetachedTestStopped()
    }

    @Test
    fun keepsUnrelatedProcessFromTheWorkDirectoryAfterATimeout() {
        // macOS kills copies of system binaries such as sleep, but not a copy of the JDK launcher
        val javaHome = File(System.getProperty("java.home"))
        val executable = javaHome.resolve("bin/java").copyTo(directory.resolve("jdk/bin/java"))
        executable.setExecutable(true)
        Files.createSymbolicLink(directory.resolve("jdk/lib").toPath(), javaHome.resolve("lib").toPath())
        val started = directory.resolve("unrelated.pid")
        val builder = ProcessBuilder(
            executable.path, "-cp", System.getProperty("java.class.path"), DetachedTestProcess::class.java.name, started.path,
        ).redirectErrorStream(true).redirectOutput(directory.resolve("unrelated.log"))
        builder.environment()[HITS_ENV] = directory.resolve("hits-of-another-run").path
        val process = builder.start()
        try {
            while (!started.exists() && process.isAlive) Thread.sleep(50)
            val report = runTarget(first = "stuck", timeout = 3).toReport()

            assertEquals(ReportStatus.TIMEOUT, report.mutants.first().status)
            assertFalse(process.waitFor(1, TimeUnit.SECONDS), "The timeout stopped an unrelated process")
        } finally {
            process.destroyForcibly().waitFor()
        }
    }

    @Test
    fun keepsVerdictAndExplainsWhenTestInventoryChanges() {
        val result = runTarget(first = "fail+otherTest", second = "otherTest")
        val report = result.toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("Boundary.different"), report.mutants[0].failedTests)
        assertEquals(List(2) { "test inventory differs from baseline" }, report.mutants.take(2).map { it.reason })
        assertFalse(result.failed)
    }

    @Test
    fun countsTestProcessCrashAsKilled() {
        val result = runTarget(first = "crash", second = "crash+noXml")
        val report = result.toReport()

        val reason = "test task failed without reporting a failed test; test inventory differs from baseline"
        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.KILLED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(reason, reason), report.mutants.take(2).map { it.reason })
        assertFalse(result.failed)
    }

    @Test
    fun requiresSelectedHitForFailuresAndCrashes() {
        assertMutantErrors(
            "fail+noHit" to "expected hit for 1, found []",
            "crash+noHit" to "test task failed without reporting a failed test; expected hit for 2, found []",
        )
    }

    @Test
    fun requiresOnlyTheSelectedHitForSurvivors() {
        assertMutantErrors(
            "noHit" to "expected hit for 1, found []",
            "wrongHit" to "expected hit for 2, found [3]",
        )
    }

    @Test
    fun reportsABuildThatFailsBeforeTheTestsAsAnErrorForEveryMutant() {
        val report = runTarget(first = "otherTaskFails").toReport()

        assertEquals(listOf(ReportStatus.ERROR, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(List(2) { "Gradle exited with 1 before the tests finished" }, report.mutants.take(2).map { it.reason })
        assertEquals(listOf("build", "0"), invocations())
    }

    @Test
    fun continuesInANewBuildAfterAMutantTakesDownTheBuild() {
        val report = runTarget(first = "buildDies").toReport()

        assertEquals(listOf(ReportStatus.ERROR, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("Gradle exited with 1 before the tests finished", report.mutants[0].reason)
        assertEquals("jvm/build-1.log", report.mutants[0].log)
        assertEquals(listOf("build", "0", "1", "2"), invocations())
    }

    @Test
    fun stopsABuildThatDoesNotEndTheTestsAfterTheTimeLimit() {
        val report = runTarget(first = "stuck", timeout = 1).toReport()

        assertEquals(listOf(ReportStatus.TIMEOUT, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("tests exceeded 1s", report.mutants[0].reason)
    }

    @Test
    fun stopsABuildThatDoesNotStartTheTests() {
        val report = runTarget(first = "neverStarts").toReport()

        assertEquals(listOf(ReportStatus.ERROR, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("Gradle did not start the tests within 5s", report.mutants.first().reason)
    }

    @Test
    fun keepsTheVerdictsOfABuildThatDoesNotEndAfterTheTests() {
        val report = runTarget(second = "neverEnds").toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
    }

    @Test
    fun startsNewBuildsForMutantsThatABuildDidNotRun() {
        val report = runTarget(first = "fail+onlyOneRun").toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("build", "0", "1", "2"), invocations())
    }

    @Test
    fun reportsTaskFailureAfterPassingTestsAsAnError() {
        val result = runTarget(first = "crash", second = "postTestFails")
        val report = result.toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("test task failed without a failure in its tests", report.mutants[1].reason)
        assertTrue(result.failed)
    }

    @Test
    fun rejectsMalformedTestResultsEvenAfterACrash() {
        val report = runTarget(first = "crash+brokenXml", second = "brokenXml").toReport()

        assertEquals(listOf(ReportStatus.ERROR, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertTrue(report.mutants.take(2).none { it.reason.isNullOrEmpty() })
    }

    @Test
    fun rejectsSuccessWithoutExecutedTests() {
        assertMutantErrors(
            "skipAll" to "test result XML is missing or has no executed tests",
            "noXml" to "test result XML is missing or has no executed tests",
        )
    }

    @Test
    fun failedBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "fail").toReport()

        assertEquals(ReportStatus.ERROR, report.baseline?.status)
        assertEquals("baseline tests failed", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun crashedBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "crash").toReport()

        assertEquals(ReportStatus.ERROR, report.baseline?.status)
        assertEquals("test task failed without reporting a failed test", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun timedOutBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "hang", timeout = 1).toReport()

        assertEquals(ReportStatus.TIMEOUT, report.baseline?.status)
        assertEquals("tests exceeded 1s", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun failedPreparationBlocksTestRuns() {
        val report = runTarget(build = "fail").toReport()

        assertEquals(
            ReportManifestError(
                "Could not load the mutation manifest because the preparation build failed.",
                "Gradle exited with 1", "jvm/build.log",
            ),
            report.manifestError,
        )
        assertNull(report.baseline)
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("build"), invocations())
    }

    @Test
    fun removesStaleManifestWhenPreparationCannotStart() {
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        manifest.writeText("stale")
        val report = MutationRunner(
            "jvm", directory, directory.resolve("output"), { listOf(directory.resolve("missing-gradle").path) },
            ":shared:buildMutationTests", ":shared:jvmTest", null,
        ).run().toReport()

        assertNull(report.baseline)
        assertTrue("missing-gradle" in assertNotNull(report.manifestError).cause)
        assertTrue(report.mutants.isEmpty())
        assertFalse(manifest.exists())
    }

    @Test
    fun preparationHasNoTimeLimit() {
        val report = runTarget(build = "slow", timeout = 3).toReport()

        assertEquals(ReportStatus.PASSED, report.baseline?.status)
    }

    @Test
    fun derivesMutantTimeoutFromBaselineDuration() {
        assertEquals(10, mutantTimeoutSeconds(Duration.ZERO))
        assertEquals(40, mutantTimeoutSeconds(10.seconds))
        assertEquals(14, mutantTimeoutSeconds(1_100.milliseconds))
    }

    @Test
    fun limitsMutantsByBaselineDurationWhenTimeoutIsNotSpecified() {
        val verdict = assertIs<TargetResult.ManifestLoaded>(runTarget(first = "hang", timeout = null)).mutants.first().verdict

        val timeout = assertIs<MutationVerdict.Timeout>(verdict)
        assertTrue(timeout.timeoutSeconds in 11..29, "Timeout was ${timeout.timeoutSeconds}s")
    }

    @Test
    fun ignoresStaleTestResults() {
        val xml = directory.resolve("mutation/runs/jvm/0/0/0/results/0/TEST-Stale.xml")
        xml.parentFile.mkdirs()
        xml.writeText("""<testsuite tests="1"><testcase classname="Stale" name="stale"/></testsuite>""")
        val report = runTarget(baseline = "noXml").toReport()

        assertEquals(ReportStatus.ERROR, report.baseline?.status)
        assertEquals("test result XML is missing or has no executed tests", report.baseline?.reason)
        assertFalse(xml.exists())
    }

    @Test
    fun rejectsDoctypeDeclarationsInTestResults() {
        val report = runTarget(baseline = "doctype").toReport()

        assertEquals(ReportStatus.ERROR, report.baseline?.status)
        assertTrue(report.baseline?.reason?.contains("DOCTYPE") == true)
        assertEquals(listOf("build", "0"), invocations())
    }

    @Test
    fun rejectsAnEmptyManifestBeforeRunningTests() {
        val report = runTarget(build = "emptyManifest").toReport()

        assertNull(report.baseline)
        assertEquals("The mutation manifest file is invalid.", report.manifestError?.summary)
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("build"), invocations())
    }

    @Test
    fun distinguishesUnavailableManifestsFromAnEmptyManifestInTheHtmlReport() {
        val jvm = runTarget().toReport()
        val cases = listOf(
            "fail" to """<span class="ERROR">ERROR</span>""" +
                "<p>Could not load the mutation manifest because the preparation build failed.</p>",
            "emptyManifest" to """<span class="ERROR">ERROR</span><p>The mutation manifest file is invalid.</p>""",
            "noSites" to """<span class="ABSENT">ABSENT</span>""",
        )
        for ((build, expected) in cases) {
            val native = runTarget(build = build, baseline = "noHit")
            val output = directory.resolve("output")
            MutationReport.write(output, directory, linkedMapOf("jvm" to jvm, "macosArm64" to native.toReport()))

            val cells = output.resolve("report.html").readText().substringAfter("<tbody>").substringBefore("</tbody>")
                .split("</tr>").filter { it.isNotEmpty() }
                .map { it.substringAfterLast("<td>").substringBefore("</td>") }
            assertEquals(List(jvm.mutants.size) { expected }, cells, build)

            val report = Json.parseToJsonElement(output.resolve("report.json").readText()).jsonObject
            val target = report.getValue("targets").jsonObject.getValue("macosArm64").jsonObject
            val keys = if (build == "noSites") setOf("baseline", "mutants") else setOf("mutants", "manifestError")
            assertEquals(keys, target.keys, build)
        }
    }

    private val detachedPid get() = directory.resolve("detached.pid")

    private fun assertDetachedTestStopped() {
        ProcessHandle.of(detachedPid.readText().toLong()).ifPresent { process ->
            try {
                process.onExit().get(5, TimeUnit.SECONDS)
            } finally {
                process.destroyForcibly()
            }
        }
    }

    private fun assertMutantErrors(first: Pair<String, String>, second: Pair<String, String>) {
        val result = runTarget(first = first.first, second = second.first)
        val report = result.toReport()

        assertEquals(listOf(ReportStatus.ERROR, ReportStatus.ERROR, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(first.second, second.second), report.mutants.take(2).map { it.reason })
        assertTrue(result.failed)
    }

    @Test
    fun putsClassesInTheSecondPartWhenTheyTakeLongerThanStartingTheTestsAgain() {
        val classes = mapOf("Slow" to 6.seconds, "Fast" to 1.seconds, "Medium" to 2.seconds)

        assertEquals(listOf(setOf("Slow"), setOf("Fast", "Medium")), splitTests(12.seconds, classes, mutants = 10))
        assertEquals(listOf(emptySet()), splitTests(20.seconds, classes, mutants = 10))
        assertEquals(listOf(emptySet()), splitTests(6.seconds, mapOf("Slow" to 6.seconds), mutants = 10))
        assertEquals(listOf(emptySet()), splitTests(12.seconds, classes, mutants = 1))
    }

    @Test
    fun runsSlowTestsOnlyIfTheOthersPass() {
        val report = runTarget(build = "slowTest").toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(null, null), report.mutants.take(2).map { it.reason })
        val split = listOf(setOf("Slow"), setOf("Boundary"))
        assertEquals(listOf(listOf(emptySet()), split, split), excludedTests())
    }

    @Test
    fun runsAllTestsTogetherIfTheyFailInParts() {
        val report = runTarget(build = "slowTest", baseline = "failsInParts").toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(emptySet()), excludedTests().last())
    }

    @Test
    fun sharesTheMutantsBetweenWorkersThatEachRunTheBaseline() {
        val report = runTarget(workers = 2).toReport()

        assertEquals(listOf(ReportStatus.KILLED, ReportStatus.SURVIVED, ReportStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("jvm/1.log", "jvm/worker-1/2.log"), report.mutants.take(2).map { it.log })
        assertEquals(listOf("0", "0", "1", "2", "build"), invocations().sorted())
    }

    @Test
    fun rejectsTestsThatFailWhenWorkersRunThemAtTheSameTime() {
        val report = runTarget(baseline = "failsTogether", workers = 2).toReport()

        assertEquals("baseline tests failed in one of 2 workers", report.baseline?.reason)
        assertEquals(List(3) { "baseline did not pass" }, report.mutants.map { it.reason })
    }

    private fun assertMutantsBlockedByBaseline(report: ReportTarget) {
        assertEquals(List(3) { ReportStatus.ERROR to "baseline did not pass" }, report.mutants.map { it.status to it.reason })
        assertEquals(listOf("build", "0"), invocations())
    }

    private fun runTarget(
        build: String = "ok",
        baseline: String = "pass",
        first: String = "fail",
        second: String = "pass",
        timeout: Int? = 10,
        workers: Int = 1,
    ): TargetResult {
        val java = File(System.getProperty("java.home"), "bin/java")
        val classpath = listOf(
            RunnerTestProcess::class.java, TestRunFiles::class.java, Unit::class.java, Json::class.java, KSerializer::class.java,
        ).joinToString(File.pathSeparator) {
            File(it.protectionDomain.codeSource.location.toURI()).path
        }
        val command = listOf(
            java.path, "-cp", classpath, RunnerTestProcess::class.java.name, directory.path, build, baseline, first, second,
        )
        return MutationRunner(
            "jvm", directory, directory.resolve("output"), { cache -> cache.mkdirs(); command },
            ":shared:buildMutationTests", ":shared:jvmTest", timeout, workers, stuckTaskSeconds = 1, stuckBuildSeconds = 5,
        ).run()
    }

    private fun invocations(): List<String> = directory.resolve("invocations.txt").readLines()

    private fun excludedTests(): List<List<Set<String>>> =
        directory.resolve("requests.txt").readLines().map { Json.decodeFromString<TestRequest>(it).excludedTests }
}

internal object RunnerTestProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val directory = File(args[0])
        check(System.getenv(ACTIVE_ID_ENV) == null && System.getenv(HITS_ENV) == null)
        val gradleArgs = args.drop(5)
        when (val tasks = gradleArgs.filterNot { it.startsWith("-P") }) {
            listOf(":shared:buildMutationTests") -> build(directory, args[1])
            listOf(":shared:jvmTest", "--rerun") -> {
                val build = TestBuildFiles(File(gradleArgs.single { it.startsWith("-P$TESTS_PROPERTY=") }.substringAfter('=')))
                val request = build.readRequest()
                directory.resolve("requests.txt").appendText(Json.encodeToString(request) + "\n")
                val behaviors = request.ids.associateWith { args[2 + it].split('+').toSet() }
                if (behaviors.values.any { "otherTaskFails" in it }) exitProcess(1)
                if (behaviors.values.any { "neverStarts" in it }) Thread.sleep(30_000)
                behaviors.forEach { (id, behavior) ->
                    val files = build.run(id)
                    files.start()
                    val start = System.nanoTime()
                    val classes = if (args[1] == "slowTest") setOf("Boundary", "Slow") else setOf("Boundary")
                    val parts = request.excludedTests.map { classes - it }
                    val result = test(directory, build, id, behavior, parts)
                    if ("hang" in behavior) Thread.sleep(request.limitSeconds * 1000L)
                    if ("stuck" in behavior) Thread.sleep(30_000)
                    File(request.logs, "$id.log").apply { parentFile.mkdirs() }.writeText("ran $id")
                    val testRunFailed = "fail" in behavior || "crash" in behavior
                    files.finish(TestRunOutcome(result, testRunFailed, (System.nanoTime() - start) / 1_000_000))
                    if ("onlyOneRun" in behavior) exitProcess(0)
                    if ("neverEnds" in behavior) Thread.sleep(30_000)
                }
            }
            else -> error("Unexpected tasks: $tasks")
        }
    }

    private fun build(directory: File, behavior: String) {
        directory.resolve("invocations.txt").appendText("build\n")
        if (behavior == "fail") exitProcess(1)
        if (behavior == "slow") Thread.sleep(3_500)
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        val records = """
            {"skippedSources":["../shared/Linked.kt"],"mutations":[
                {"id":3,"file":"Logic.kt","line":3,"column":5,"endLine":3,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"c < d","replacement":"c <= d"},
                {"id":1,"file":"Logic.kt","line":1,"column":5,"endLine":1,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"a < b","replacement":"a <= b"},
                {"id":2,"file":"Logic.kt","line":1,"column":5,"endLine":2,"endColumn":4,
                 "mutatorName":"BlockStatement","original":"a < b\n+ c","replacement":""}
            ]}
        """.trimIndent()
        manifest.writeText(
            when {
                behavior == "emptyManifest" -> " \n"
                behavior == "noSites" -> """{"mutations":[],"skippedSources":[]}"""
                behavior.startsWith("missing:") ->
                    records.replaceFirst(Regex(""",\s*"${behavior.substringAfter(':')}":(\d+|"[^"]*")"""), "")
                else -> records
            },
        )
    }

    private fun test(
        directory: File,
        build: TestBuildFiles,
        id: Int,
        behavior: Set<String>,
        parts: List<Set<String>>,
    ): TestTaskResult {
        val files = build.run(id)
        directory.resolve("invocations.txt").appendText("$id\n")
        val hits = when {
            "noHit" in behavior -> emptyList()
            id == BASELINE_ID -> listOf("1", "2")
            "wrongHit" in behavior -> listOf("3")
            else -> listOf("$id")
        }
        hits.forEach { files.hits.resolve(it).createNewFile() }
        if ("editSource" in behavior) {
            val manifest = directory.resolve("mutation/jvm.json")
            manifest.writeText(manifest.readText().replace("a < b", "b < a"))
        }
        if ("deleteManifest" in behavior) directory.resolve("mutation/jvm.json").delete()
        if ("detachedTest" in behavior) startDetachedTest(directory, files.hits, "replacedEnvironment" in behavior)
        if ("buildDies" in behavior) exitProcess(1)

        val runsWithOtherWorker = "failsTogether" in behavior && !directory.resolve("running").createNewFile()
        val failed = "fail" in behavior || runsWithOtherWorker || "failsInParts" in behavior && parts.size > 1
        val crashed = "crash" in behavior
        val skipped = crashed || "skipAll" in behavior
        val result = if (failed) "<failure/>" else if (skipped) "<skipped/>" else ""
        val doctype = if ("doctype" in behavior) "<!DOCTYPE testsuite>" else ""
        val document = """$doctype<testsuite tests="2" failures="${if (failed) 1 else 0}" skipped="${if (skipped) 2 else 1}" errors="0">
                <testcase classname="Boundary" name="${if ("otherTest" in behavior) "different" else "equal"}">
                    $result
                    <system-out>MUTATION_HIT 3</system-out>
                </testcase>
                <testcase classname="Boundary" name="skipped"><skipped/></testcase>
                <system-out>MUTATION_HIT 3</system-out>
            </testsuite>"""
        val slowDocument = """<testsuite tests="1"><testcase classname="Slow" name="slow" time="5"/></testsuite>"""
        val documents = mapOf(
            "Boundary" to if ("brokenXml" in behavior) document.removeSuffix("</testsuite>") else document,
            "Slow" to slowDocument,
        )
        if ("noXml" !in behavior) {
            parts.take(if (failed) 1 else parts.size).forEachIndexed { index, classes ->
                for (name in classes) {
                    val xml = files.results.resolve("$index/TEST-$name.xml")
                    xml.parentFile.mkdirs()
                    xml.writeText(documents.getValue(name))
                }
            }
        }
        return when {
            "hang" in behavior -> TestTaskResult.TIMED_OUT
            failed || crashed || "postTestFails" in behavior -> TestTaskResult.FAILED
            else -> TestTaskResult.PASSED
        }
    }

    private fun startDetachedTest(directory: File, hitDirectory: File, replacedEnvironment: Boolean) {
        val java = File(System.getProperty("java.home"), "bin/java")
        val started = directory.resolve("detached.pid")
        val classpath = System.getProperty("java.class.path")
        val property = if (replacedEnvironment) "'-D$HITS_ENV=${hitDirectory.path}'" else ""
        // The shell exits at once, so the test is not a descendant of this process, as with a Gradle daemon
        val script = "'${java.path}' $property -cp '$classpath' ${DetachedTestProcess::class.java.name} '${started.path}' >/dev/null 2>&1 &"
        val builder = ProcessBuilder("sh", "-c", script)
        if (!replacedEnvironment) builder.environment()[HITS_ENV] = hitDirectory.path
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
