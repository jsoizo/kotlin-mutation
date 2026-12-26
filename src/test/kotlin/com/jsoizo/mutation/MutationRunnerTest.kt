package com.jsoizo.mutation

import com.jsoizo.mutation.contract.MutatorName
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

        assertEquals(BaselineStatus.PASSED, report.baseline?.status)
        assertEquals(listOf(1, 2, 3), report.mutants.map { it.id })
        assertEquals(listOf("Boundary.equal"), report.mutants.first().failedTests)
        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("../shared/Linked.kt"), report.skippedSources)
        assertEquals(listOf("build", "0", "1", "2", "0"), invocations())
        assertTrue(directory.resolve("output").resolve(requireNotNull(report.mutants[0].log)).readText().contains("ACTIVE_ID=1"))
        assertFalse(directory.resolve("output/jvm/3.log").exists())
    }

    @Test
    fun rejectsLinkedLogDirectoryBeforePreparation() {
        val outside = directory.resolve("outside").apply { mkdirs() }
        val log = outside.resolve("build.log").apply { writeText("keep") }
        val output = directory.resolve("output").apply { mkdirs() }
        Files.createSymbolicLink(output.resolve("jvm").toPath(), outside.toPath())

        val result = runTarget()

        assertEquals("keep", log.readText())
        assertIs<TargetResult.ManifestUnavailable>(result)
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
        val report = result.toReport()

        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(
            ReportBaseline(BaselineStatus.ERROR, "baseline tests failed", "jvm/final-baseline.log", listOf("Boundary.equal")),
            report.finalBaseline,
        )
        assertTrue(result.failed)
        assertTrue("KILLED and TIMEOUT results can be wrong" in result.warnings("jvm").first())
    }

    @Test
    fun repeatsTheBaselineOnlyIfAMutantWasDetected() {
        val result = runTarget(first = "pass", finalBaseline = "fail")

        assertNull(result.toReport().finalBaseline)
        assertEquals(listOf("build", "0", "1", "2"), invocations())
        assertFalse(result.failed)
    }

    @Test
    fun carriesMutationDetailsForMutantsAtTheSamePosition() {
        val mutants = runTarget().toReport().mutants

        assertEquals(
            listOf(
                ReportMutant(
                    1, "Logic.kt", 1, 5, 1, 10, MutatorName.EqualityOperator, "a < b", "a <= b", MutantStatus.KILLED,
                    log = mutants[0].log, failedTests = listOf("Boundary.equal"),
                ),
                ReportMutant(
                    2, "Logic.kt", 1, 5, 2, 4, MutatorName.ConditionalExpression, "a < b\n+ c", "false", MutantStatus.SURVIVED,
                    log = mutants[1].log,
                ),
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

        assertEquals(listOf(MutantStatus.TIMEOUT, MutantStatus.ERROR, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("Gradle exceeded 3s", report.mutants[0].reason)
        assertEquals("Gradle exceeded 3s; expected hit for 2, found []", report.mutants[1].reason)
        assertTrue(result.failed)
        assertFalse(assertIs<TargetResult.ManifestLoaded>(result).let { it.copy(mutants = it.mutants.take(1)) }.failed)
    }

    @Test
    fun startsTheTimeLimitWhenTheMutantIsReached() {
        val report = runTarget(first = "fail", second = "startsLate", timeout = null).toReport()

        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
    }

    @Test
    fun rejectsVerdictsAfterMutationSitesChange() {
        for (change in listOf("editSource", "deleteManifest")) {
            val result = runTarget(first = "fail+$change", second = "pass")
            val report = result.toReport()

            assertEquals(listOf(MutantStatus.ERROR, MutantStatus.ERROR, MutantStatus.NO_COVERAGE), report.mutants.map { it.status }, change)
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
        val builder = ProcessBuilder(
            executable.path, "-cp", System.getProperty("java.class.path"), DetachedTestProcess::class.java.name, started.path,
        ).redirectErrorStream(true).redirectOutput(directory.resolve("unrelated.log"))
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
    fun keepsVerdictAndExplainsWhenTestInventoryChanges() {
        val result = runTarget(first = "fail+otherTest", second = "otherTest")
        val report = result.toReport()

        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("Boundary.different"), report.mutants[0].failedTests)
        assertEquals(List(2) { "test inventory differs from baseline" }, report.mutants.take(2).map { it.reason })
        assertFalse(result.failed)
    }

    @Test
    fun failFastAppliesOnlyToMutantsAndDoesNotReportMissingTests() {
        val report = runTarget(first = "fail+otherTest", second = "otherTest", failFast = true).toReport()

        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.SURVIVED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(null, "test inventory differs from baseline"), report.mutants.take(2).map { it.reason })
        val passedValues = listOf("baseline", "1", "2").map { log ->
            directory.resolve("output/jvm/$log.log").readLines().single { "FAIL_FAST=" in it }
        }
        assertEquals(listOf("FAIL_FAST=false", "FAIL_FAST=true", "FAIL_FAST=true"), passedValues)
    }

    @Test
    fun countsTestProcessCrashAsKilled() {
        val result = runTarget(first = "crash", second = "crash+noXml")
        val report = result.toReport()

        val reason = "test task failed without reporting a failed test; test inventory differs from baseline"
        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.KILLED, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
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
    fun reportsGradleFailuresAsErrors() {
        val report = runTarget(first = "otherTaskFails").toReport()

        assertEquals(MutantStatus.ERROR, report.mutants[0].status)
        assertEquals("Gradle exited with 1, XML reported 0 failures", report.mutants[0].reason)
    }

    @Test
    fun reportsTaskFailureAfterPassingTestsAsAnError() {
        val result = runTarget(first = "crash", second = "postTestFails")
        val report = result.toReport()

        assertEquals(listOf(MutantStatus.KILLED, MutantStatus.ERROR, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("Gradle exited with 1, XML reported 0 failures", report.mutants[1].reason)
        assertTrue(result.failed)
    }

    @Test
    fun rejectsMalformedTestResultsEvenAfterACrash() {
        val report = runTarget(first = "crash+brokenXml", second = "brokenXml").toReport()

        assertEquals(listOf(MutantStatus.ERROR, MutantStatus.ERROR, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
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

        assertEquals(BaselineStatus.ERROR, report.baseline?.status)
        assertEquals("baseline tests failed", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun crashedBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "crash").toReport()

        assertEquals(BaselineStatus.ERROR, report.baseline?.status)
        assertEquals("test task failed without reporting a failed test", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun timedOutBaselineBlocksMutantRuns() {
        val report = runTarget(baseline = "hang", timeout = 1).toReport()

        assertEquals(BaselineStatus.TIMEOUT, report.baseline?.status)
        assertEquals("Gradle exceeded 1s", report.baseline?.reason)
        assertMutantsBlockedByBaseline(report)
    }

    @Test
    fun failedPreparationBlocksTestRuns() {
        val report = runTarget(build = "fail").toReport()

        val log = directory.resolve("output/jvm/build.log")
        assertEquals(
            ReportManifestError(
                "Could not load the mutation manifest because the preparation build failed.",
                "Gradle exited with 1", "jvm/build.log",
            ),
            report.manifestError,
        )
        assertNull(report.baseline)
        assertTrue(log.readText().contains("ACTIVE_ID=0"))
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("build"), invocations())
    }

    @Test
    fun removesStaleManifestWhenPreparationCannotStart() {
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        manifest.writeText("stale")
        val report = MutationRunner(
            "jvm", directory, directory.resolve("output"),
            GradleCommand.Cli(listOf(directory.resolve("missing-gradle").path)),
            ":shared:buildMutationTests", ":shared:jvmTest", null, failFast = false,
        ).run().toReport()

        assertNull(report.baseline)
        assertTrue("missing-gradle" in assertNotNull(report.manifestError).cause)
        assertTrue(report.mutants.isEmpty())
        assertFalse(manifest.exists())
    }

    @Test
    fun preparationHasNoTimeLimit() {
        val report = runTarget(build = "slow", timeout = 3).toReport()

        assertEquals(BaselineStatus.PASSED, report.baseline?.status)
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
        val xml = directory.resolve("test-results/jvmTest/TEST-Stale.xml")
        xml.parentFile.mkdirs()
        xml.writeText("""<testsuite tests="1"><testcase classname="Stale" name="stale"/></testsuite>""")
        val report = runTarget(baseline = "noXml").toReport()

        assertEquals(BaselineStatus.ERROR, report.baseline?.status)
        assertEquals("test result XML is missing or has no executed tests", report.baseline?.reason)
        assertFalse(xml.exists())
    }

    @Test
    fun rejectsDoctypeDeclarationsInTestResults() {
        val report = runTarget(baseline = "doctype").toReport()

        assertEquals(BaselineStatus.ERROR, report.baseline?.status)
        assertTrue(report.baseline?.reason?.contains("DOCTYPE") == true)
        assertEquals(listOf("build", "0"), invocations())
    }

    @Test
    fun rejectsInvalidManifestsBeforeRunningTests() {
        val cases = listOf("emptyManifest", "duplicateId", "zeroId", "badPosition", "emptyFile", "emptyOriginal")
        for (build in cases) {
            val report = runTarget(build = build).toReport()

            assertNull(report.baseline, build)
            assertEquals("The mutation manifest file is invalid.", report.manifestError?.summary, build)
            assertTrue(report.mutants.isEmpty(), build)
        }
        assertEquals(List(cases.size) { "build" }, invocations())
    }

    @Test
    fun distinguishesUnavailableManifestsFromAnEmptyManifestInTheHtmlReport() {
        val jvm = assertIs<TargetResult.ManifestLoaded>(runTarget())
        val cases = listOf(
            "fail" to """<span class="ERROR">ERROR</span>""" +
                "<p>Could not load the mutation manifest because the preparation build failed.</p>",
            "emptyManifest" to """<span class="ERROR">ERROR</span><p>The mutation manifest file is invalid.</p>""",
            "noSites" to """<span class="ABSENT">ABSENT</span>""",
        )
        for ((build, expected) in cases) {
            val native = runTarget(build = build, baseline = "noHit")
            val output = directory.resolve("output")
            MutationReport.write(output, directory, linkedMapOf("jvm" to jvm, "macosArm64" to native))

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

    private fun assertDetachedProcessStopped() {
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

        assertEquals(listOf(MutantStatus.ERROR, MutantStatus.ERROR, MutantStatus.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf(first.second, second.second), report.mutants.take(2).map { it.reason })
        assertTrue(result.failed)
    }

    private fun assertMutantsBlockedByBaseline(report: ReportTarget) {
        assertEquals(List(3) { MutantStatus.ERROR to "baseline did not pass" }, report.mutants.map { it.status to it.reason })
        assertEquals(listOf("build", "0"), invocations())
    }

    private fun runTarget(
        build: String = "ok",
        baseline: String = "pass",
        first: String = "fail",
        second: String = "pass",
        finalBaseline: String = "pass",
        timeout: Int? = 10,
        failFast: Boolean = false,
    ): TargetResult {
        val java = File(System.getProperty("java.home"), "bin/java")
        val classpath = listOf(RunnerTestProcess::class.java, Unit::class.java).joinToString(File.pathSeparator) {
            File(it.protectionDomain.codeSource.location.toURI()).path
        }
        val command = listOf(
            java.path, "-cp", classpath, RunnerTestProcess::class.java.name, directory.path, build, baseline, first, second, finalBaseline,
        )
        return MutationRunner(
            "jvm", directory, directory.resolve("output"),
            GradleCommand.Cli(command), ":shared:buildMutationTests", ":shared:jvmTest", timeout, failFast,
        ).run()
    }

    private fun invocations(): List<String> = directory.resolve("invocations.txt").readLines()
}

internal object RunnerTestProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val directory = File(args[0])
        check(System.getenv(ACTIVE_ID_ENV) == null && System.getenv(HITS_ENV) == null)
        val gradleArgs = args.drop(6)
        val activeId = gradleArgs.single { it.startsWith("-P$ACTIVE_ID_PROPERTY=") }.substringAfter('=')
        val hitDirectory = File(gradleArgs.single { it.startsWith("-P$HITS_PROPERTY=") }.substringAfter('='))
        println("ACTIVE_ID=$activeId")
        gradleArgs.singleOrNull { it.startsWith("-P$FAIL_FAST_PROPERTY=") }?.let { println("FAIL_FAST=${it.substringAfter('=')}") }
        when (val tasks = gradleArgs.filterNot { it.startsWith("-P") }) {
            listOf(":shared:buildMutationTests") -> build(directory, args[1])
            listOf(":shared:jvmTest", "--rerun") ->
                test(directory, hitDirectory, activeId, args[behaviorIndex(directory, activeId)].split('+').toSet())
            else -> error("Unexpected tasks: $tasks")
        }
    }

    private fun behaviorIndex(directory: File, activeId: String): Int {
        val isFinalBaseline = activeId == "0" && "0" in directory.resolve("invocations.txt").readLines()
        return if (isFinalBaseline) 5 else 2 + activeId.toInt()
    }

    private fun build(directory: File, behavior: String) {
        directory.resolve("invocations.txt").appendText("build\n")
        if (behavior == "fail") exitProcess(1)
        if (behavior == "slow") Thread.sleep(3_500)
        val manifest = directory.resolve("mutation/jvm.json")
        manifest.parentFile.mkdirs()
        val records = """
            {"skippedSources":["../shared/Linked.kt"],"mutations":[
                {"id":3,"mutation":{"file":"Logic.kt","line":3,"column":5,"endLine":3,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"c < d","replacement":"c <= d"}},
                {"id":1,"mutation":{"file":"Logic.kt","line":1,"column":5,"endLine":1,"endColumn":10,
                 "mutatorName":"EqualityOperator","original":"a < b","replacement":"a <= b"}},
                {"id":2,"mutation":{"file":"Logic.kt","line":1,"column":5,"endLine":2,"endColumn":4,
                 "mutatorName":"ConditionalExpression","original":"a < b\n+ c","replacement":"false"}}
            ]}
        """.trimIndent()
        manifest.writeText(
            when {
                behavior == "emptyManifest" -> " \n"
                behavior == "noSites" -> """{"mutations":[],"skippedSources":[]}"""
                behavior == "duplicateId" -> records.replaceFirst("\"id\":3", "\"id\":1")
                behavior == "zeroId" -> records.replaceFirst("\"id\":3", "\"id\":0")
                behavior == "badPosition" -> records.replaceFirst("\"endColumn\":10", "\"endColumn\":-1")
                behavior == "emptyFile" -> records.replaceFirst("Logic.kt", "")
                behavior == "emptyOriginal" -> records.replaceFirst("c < d", "")
                behavior.startsWith("missing:") ->
                    records.replaceFirst(Regex(""",\s*"${behavior.substringAfter(':')}":(\d+|"[^"]*")"""), "")
                else -> records
            },
        )
    }

    private fun test(directory: File, hitDirectory: File, activeId: String, behavior: Set<String>) {
        directory.resolve("invocations.txt").appendText("$activeId\n")
        if ("startsLate" in behavior) Thread.sleep(15_000)
        val hits = when {
            "noHit" in behavior -> emptyList()
            activeId == "0" -> listOf("1", "2")
            "wrongHit" in behavior -> listOf("3")
            else -> listOf(activeId)
        }
        hits.forEach { hitDirectory.resolve(it).createNewFile() }
        if ("symlinkHit" in behavior) {
            Files.createSymbolicLink(hitDirectory.resolve("link").toPath(), directory.resolve("sentinel").toPath())
        }
        if ("startsLate" in behavior) Thread.sleep(1_000)
        if ("editSource" in behavior) {
            val manifest = directory.resolve("mutation/jvm.json")
            manifest.writeText(manifest.readText().replace("a < b", "b < a"))
        }
        if ("deleteManifest" in behavior) directory.resolve("mutation/jvm.json").delete()
        if ("detachedTest" in behavior) startDetachedTest(directory, hitDirectory, "replacedEnvironment" in behavior)
        if ("daemon" in behavior) {
            startDetachedTest(directory, hitDirectory = null, replacedEnvironment = false)
            File("${hitDirectory.path}.pid").writeText(directory.resolve("detached.pid").readText())
        }
        if ("hang" in behavior) Thread.sleep(30_000)

        val failed = "fail" in behavior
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
        if ("noXml" !in behavior) {
            val xml = directory.resolve("test-results/jvmTest/TEST-Boundary.xml")
            xml.parentFile.mkdirs()
            xml.writeText(if ("brokenXml" in behavior) document.removeSuffix("</testsuite>") else document)
        }
        if (failed || crashed) directory.resolve("mutation/jvm-test-run-failed").createNewFile()
        val failedTask = when {
            failed || crashed || "postTestFails" in behavior -> ":shared:jvmTest"
            "otherTaskFails" in behavior -> ":shared:compileKotlinJvm"
            else -> return
        }
        println("Execution failed for task '$failedTask'.")
        exitProcess(1)
    }

    private fun startDetachedTest(directory: File, hitDirectory: File?, replacedEnvironment: Boolean) {
        val java = File(System.getProperty("java.home"), "bin/java")
        val started = directory.resolve("detached.pid")
        val classpath = System.getProperty("java.class.path")
        val property = if (replacedEnvironment) "'-D$HITS_ENV=${hitDirectory?.path}'" else ""
        // The shell exits at once, so the test is not a descendant of this process, as with a Gradle daemon
        val script = "'${java.path}' $property -cp '$classpath' ${DetachedTestProcess::class.java.name} '${started.path}' >/dev/null 2>&1 &"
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
