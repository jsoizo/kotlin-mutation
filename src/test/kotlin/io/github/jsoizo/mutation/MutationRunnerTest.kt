package io.github.jsoizo.mutation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.system.exitProcess

class MutationRunnerTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun runsOnlyCoveredMutantsAndKeepsTheirLogs() {
        val report = runTarget("normal")

        assertEquals(Status.PASSED, report.baseline.status)
        assertEquals(listOf(1, 2, 3), report.mutants.map { it.id })
        assertEquals(listOf("Boundary.equal"), report.mutants.first().failedTests)
        assertEquals(listOf(Status.KILLED, Status.SURVIVED, Status.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals(listOf("0", "1", "2"), invocations())
        assertTrue(File(requireNotNull(report.mutants[0].log)).readText().contains("ACTIVE_ID=1"))
        assertFalse(directory.resolve("output/jvm/3.log").exists())
    }

    @Test
    fun requiresMatchingTestInventoryAndSelectedHit() {
        val report = runTarget("divergent")

        assertEquals(listOf(Status.ERROR, Status.ERROR, Status.NO_COVERAGE), report.mutants.map { it.status })
        assertEquals("test inventory differs from baseline", report.mutants[0].reason)
        assertEquals("expected hit for 2, found [1]", report.mutants[1].reason)
    }

    @Test
    fun failedBaselineBlocksMutantRuns() {
        val report = runTarget("failedBaseline")

        assertEquals(Status.ERROR, report.baseline.status)
        assertEquals("baseline tests failed", report.baseline.reason)
        assertEquals(listOf(Status.ERROR, Status.ERROR, Status.ERROR), report.mutants.map { it.status })
        assertEquals(listOf("0"), invocations())
    }

    @Test
    fun removesStaleManifestAndXmlBeforeStartingGradle() {
        val manifest = directory.resolve("mutation/jvm.json")
        val xml = directory.resolve("test-results/jvmTest/TEST-Stale.xml")
        for (file in listOf(manifest, xml)) {
            file.parentFile.mkdirs()
            file.writeText("stale")
        }
        val report = MutationRunner().runTarget(
            "jvm", directory, directory.resolve("output"), listOf(directory.resolve("missing-gradle").path),
            ":shared:jvmTest", 10,
        )

        assertEquals(Status.ERROR, report.baseline.status)
        assertTrue(report.mutants.isEmpty())
        assertFalse(manifest.exists())
        assertFalse(xml.exists())
    }

    @Test
    fun rejectsDoctypeDeclarationsInTestResults() {
        val report = runTarget("doctype")

        assertEquals(Status.ERROR, report.baseline.status)
        assertTrue(report.baseline.reason?.contains("DOCTYPE") == true)
        assertEquals(listOf("0"), invocations())
    }

    @Test
    fun rejectsAnEmptyManifestAfterPassingTests() {
        val report = runTarget("emptyManifest")

        assertEquals(Status.ERROR, report.baseline.status)
        assertEquals("invalid manifest: expected an array of mutants", report.baseline.reason)
        assertTrue(report.mutants.isEmpty())
        assertEquals(listOf("0"), invocations())
    }

    @Test
    fun reportsTimeoutWithoutUsingIncompleteResults() {
        val report = runTarget("slow", 1)

        assertEquals(Status.TIMEOUT, report.baseline.status)
        assertEquals("Gradle exceeded 1s", report.baseline.reason)
    }

    private fun runTarget(scenario: String, timeout: Int = 10): TargetResult {
        val java = File(System.getProperty("java.home"), "bin/java")
        val classpath = listOf(RunnerTestProcess::class.java, Unit::class.java).joinToString(File.pathSeparator) {
            File(it.protectionDomain.codeSource.location.toURI()).path
        }
        val command = listOf(java.path, "-cp", classpath, RunnerTestProcess::class.java.name, directory.path, scenario)
        return MutationRunner().runTarget("jvm", directory, directory.resolve("output"), command, ":shared:jvmTest", timeout)
    }

    private fun invocations(): List<String> = directory.resolve("invocations.txt").readLines()
}

internal object RunnerTestProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        check(args.drop(2) == listOf(":shared:jvmTest", "--rerun"))
        val directory = File(args[0])
        val scenario = args[1]
        val activeId = System.getenv("KOTLIN_MUTATION_ID")
        directory.resolve("invocations.txt").appendText("$activeId\n")
        println("ACTIVE_ID=$activeId")
        if (scenario == "slow") {
            Thread.sleep(30_000)
        }

        if (activeId == "0") {
            val manifest = directory.resolve("mutation/jvm.json")
            manifest.parentFile.mkdirs()
            manifest.writeText(
                if (scenario == "emptyManifest") " \n" else """
                    [
                        {"id":3,"file":"Logic.kt","line":3,"column":5},
                        {"id":1,"file":"Logic.kt","line":1,"column":5},
                        {"id":2,"file":"Logic.kt","line":2,"column":5}
                    ]
                """.trimIndent(),
            )
        }
        val xml = directory.resolve("test-results/jvmTest/TEST-Boundary.xml")
        xml.parentFile.mkdirs()
        val failed = scenario == "failedBaseline" || activeId == "1"
        val testCase = if (scenario == "divergent" && activeId == "1") "different" else "equal"
        val hits = when {
            activeId == "0" -> listOf("1", "2")
            scenario == "divergent" -> listOf("1")
            else -> listOf(activeId)
        }
        val hitDirectory = File(System.getenv("KOTLIN_MUTATION_HITS"))
        hits.forEach { hitDirectory.resolve(it).createNewFile() }
        val doctype = if (scenario == "doctype") "<!DOCTYPE testsuite>" else ""
        xml.writeText(
            """$doctype<testsuite tests="2" failures="${if (failed) 1 else 0}" skipped="1" errors="0">
                <testcase classname="Boundary" name="$testCase">
                    ${if (failed) "<failure/>" else ""}
                    <system-out>SCULPIN_HIT 3</system-out>
                </testcase>
                <testcase classname="Boundary" name="skipped"><skipped/></testcase>
                <system-out>SCULPIN_HIT 3</system-out>
            </testsuite>""",
        )
        exitProcess(if (failed) 1 else 0)
    }
}
