package com.jsoizo.mutation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.measureTimedValue

private const val BASELINE_TIMEOUT_SECONDS = 180

internal fun mutantTimeoutSeconds(baseline: Duration): Int = ceil((baseline * 3).toDouble(DurationUnit.SECONDS)).toInt() + 10

internal class MutationRunner {
    fun runTarget(
        target: String,
        instrumentedBuild: File,
        output: File,
        gradleCommand: List<String>,
        buildTaskPath: String,
        testTaskPath: String,
        timeoutSeconds: Int?,
    ): TargetResult {
        val manifest = instrumentedBuild.resolve("mutation/$target.json").toPath()
        val resultsDirectory = instrumentedBuild.resolve("test-results/${target}Test").toPath()
        val logDirectory = output.resolve(target)

        Files.deleteIfExists(manifest)
        prepare(gradleCommand + buildTaskPath, logDirectory.resolve("build.log"))?.let { return TargetResult(it, emptyList()) }
        val (baseline, baselineDuration) = measureTimedValue {
            runTests(
                gradleCommand, testTaskPath, resultsDirectory, logDirectory, 0,
                timeoutSeconds ?: BASELINE_TIMEOUT_SECONDS,
            )
        }
        val mutantTimeout = timeoutSeconds ?: mutantTimeoutSeconds(baselineDuration)
        val sites = try {
            readManifest(manifest)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException) throw error
            val outcome = if (baseline.outcome.status == Status.PASSED) {
                baseline.outcome.copy(status = Status.ERROR, reason = "invalid manifest: ${error.message}")
            } else baselineResult(baseline, emptyList())
            return TargetResult(outcome, emptyList())
        }
        val baselineOutcome = baselineResult(baseline, sites)
        val outcomes = sites.map { mutant ->
            val outcome = when {
                baselineOutcome.status != Status.PASSED -> Outcome(Status.ERROR, "baseline did not pass")
                mutant.id in baseline.hits -> {
                    val run = runTests(
                        gradleCommand, testTaskPath, resultsDirectory, logDirectory, mutant.id, mutantTimeout,
                    )
                    mutantResult(run, baseline, mutant.id)
                }
                else -> Outcome(Status.NO_COVERAGE)
            }
            Mutant(
                mutant.id, mutant.file, mutant.line, mutant.column, mutant.endLine, mutant.endColumn,
                mutant.mutatorName, mutant.original, mutant.replacement,
                outcome.status, outcome.reason, outcome.log, outcome.failedTests,
            )
        }
        return TargetResult(baselineOutcome, outcomes)
    }

    private fun baselineResult(run: TestRun, sites: List<MutationSite>): Outcome = when {
        run.outcome.status == Status.FAILED ->
            run.outcome.copy(status = Status.ERROR, reason = run.outcome.reason ?: "baseline tests failed")
        run.outcome.status != Status.PASSED -> run.outcome
        !sites.mapTo(mutableSetOf()) { it.id }.containsAll(run.hits) ->
            run.outcome.copy(status = Status.ERROR, reason = "baseline recorded hit IDs absent from manifest")
        else -> run.outcome
    }

    private fun readManifest(manifest: Path): List<MutationSite> {
        val sites = Json.decodeFromString<List<MutationSite>>(Files.readString(manifest))
        require(sites.distinctBy { it.id }.size == sites.size) { "duplicate mutant id" }
        return sites.sortedBy { it.id }
    }

    private fun prepare(command: List<String>, log: File): Outcome? {
        val failure = Outcome(Status.ERROR, log = log.path)
        return try {
            val exitCode = runGradle(command, log, 0, null).exitCode
            if (exitCode == 0) null else failure.copy(reason = "preparation build failed: Gradle exited with $exitCode")
        } catch (error: IOException) {
            failure.copy(reason = "preparation build could not run: ${error.message}")
        }
    }

    private fun runTests(
        command: List<String>,
        testTaskPath: String,
        resultsDirectory: Path,
        logDirectory: File,
        activeId: Int,
        timeoutSeconds: Int,
    ): TestRun {
        val log = logDirectory.resolve("$activeId.log")
        val outcome = Outcome(Status.ERROR, log = log.path)
        return try {
            xmlFiles(resultsDirectory).forEach { Files.delete(it) }
            val (exitCode, hits) = runGradle(command + listOf(testTaskPath, "--rerun"), log, activeId, timeoutSeconds)
            if (exitCode == null) {
                return TestRun(outcome.copy(status = Status.TIMEOUT, reason = "Gradle exceeded ${timeoutSeconds}s"), hits = hits)
            }
            val evidence = readTestResults(resultsDirectory)
            val failedTests = evidence.failedTests
            val result = when {
                exitCode == 1 && failedTests.isNotEmpty() -> outcome.copy(status = Status.FAILED, failedTests = failedTests)
                exitCode == 1 && reportsTaskFailure(log, testTaskPath) ->
                    outcome.copy(status = Status.FAILED, reason = "test task failed without reporting a failed test")
                exitCode != 0 || failedTests.isNotEmpty() ->
                    outcome.copy(reason = "Gradle exited with $exitCode, XML reported ${failedTests.size} failures")
                evidence.tests.keys.all { it.skipped } ->
                    outcome.copy(reason = "test result XML is missing or has no executed tests")
                else -> outcome.copy(status = Status.PASSED)
            }
            TestRun(result, evidence.tests, hits)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            TestRun(outcome.copy(reason = error.message))
        }
    }

    private fun reportsTaskFailure(log: File, taskPath: String): Boolean =
        log.useLines { lines -> lines.any { "Execution failed for task '$taskPath'" in it } }

    private fun runGradle(command: List<String>, log: File, activeId: Int, timeoutSeconds: Int?): GradleRun {
        val hits = log.resolveSibling("hits-${java.util.UUID.randomUUID()}").toPath()
        try {
            Files.createDirectories(hits)
            val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log)
            builder.environment()["KOTLIN_MUTATION_ID"] = activeId.toString()
            builder.environment()["KOTLIN_MUTATION_HITS"] = hits.toAbsolutePath().toString()
            val exitCode = awaitExit(builder.start(), timeoutSeconds)
            val reached = Files.newDirectoryStream(hits).use { paths ->
                paths.map { it.fileName.toString().toInt() }.toSet()
            }
            return GradleRun(exitCode, reached)
        } finally {
            hits.toFile().deleteRecursively()
        }
    }

    private fun awaitExit(process: Process, timeoutSeconds: Int?): Int? = try {
        when {
            timeoutSeconds == null -> process.waitFor()
            process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS) -> process.exitValue()
            else -> {
                terminate(process)
                null
            }
        }
    } catch (interrupted: InterruptedException) {
        terminate(process)
        throw interrupted
    }

    private fun terminate(process: Process) {
        val descendants = process.descendants().use { it.toList() }
        process.destroyForcibly()
        descendants.asReversed().forEach { it.destroyForcibly() }
    }

    private fun xmlFiles(directory: Path): List<Path> = try {
        Files.newDirectoryStream(directory, "*.xml").use { it.sorted() }
    } catch (_: NoSuchFileException) {
        emptyList()
    }

    private fun readTestResults(directory: Path): Evidence {
        val parser = DocumentBuilderFactory.newDefaultInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }.newDocumentBuilder()
        parser.setErrorHandler(DefaultHandler())

        val tests = mutableMapOf<TestCase, Int>()
        val failedTests = mutableListOf<String>()
        for (path in xmlFiles(directory)) {
            val suite = parser.parse(path.toFile()).documentElement
            val children = suite.childElements().toList()
            require(suite.tagName == "testsuite" && children.none { it.tagName == "error" || it.tagName == "failure" }) {
                "invalid test suite in ${path.fileName}"
            }

            val testCases = children.filter { it.tagName == "testcase" }
            var skippedCount = 0
            var failureCount = 0
            var errorCount = 0
            for (testCase in testCases) {
                require(testCase.hasAttribute("classname") && testCase.hasAttribute("name")) {
                    "missing classname or name attribute on testcase in ${path.fileName}"
                }
                val tags = testCase.childElements().map { it.tagName }.toSet()
                val skipped = "skipped" in tags
                val key = TestCase(testCase.getAttribute("classname"), testCase.getAttribute("name"), skipped)
                tests.merge(key, 1, Int::plus)
                if (skipped) skippedCount++
                if ("failure" in tags || "error" in tags) failedTests += "${key.className}.${key.name}"
                if ("failure" in tags) failureCount++
                if ("error" in tags) errorCount++
            }
            val counts = mapOf("tests" to testCases.size, "skipped" to skippedCount, "failures" to failureCount, "errors" to errorCount)
            require(counts.all { (name, count) -> (suite.getAttributeNode(name)?.value ?: "0").toInt() == count }) {
                "mismatched suite counts in ${path.fileName}"
            }
        }
        return Evidence(tests.toMap(), failedTests.sorted())
    }

    private fun mutantResult(run: TestRun, baseline: TestRun, activeId: Int): Outcome {
        val outcome = run.outcome
        val inventoryChange = "test inventory differs from baseline".takeIf { run.tests != baseline.tests }
        return when {
            outcome.status == Status.ERROR -> outcome
            run.hits != setOf(activeId) -> outcome.copy(
                status = Status.ERROR,
                reason = joinReasons(outcome.reason, "expected hit for $activeId, found ${run.hits.sorted()}"),
            )
            outcome.status == Status.TIMEOUT -> outcome
            else -> outcome.copy(
                status = if (outcome.status == Status.FAILED) Status.KILLED else Status.SURVIVED,
                reason = joinReasons(outcome.reason, inventoryChange),
            )
        }
    }

    private fun joinReasons(vararg reasons: String?): String? =
        reasons.filterNotNull().joinToString("; ").ifEmpty { null }

    private fun Element.childElements(): Sequence<Element> =
        generateSequence(firstChild) { it.nextSibling }.filterIsInstance<Element>()

    @Serializable
    private data class MutationSite(
        val id: Int,
        val file: String,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
        val mutatorName: String,
        val original: String,
        val replacement: String,
    ) {
        init {
            require(listOf(id, line, column, endLine, endColumn).all { it > 0 }) { "mutant $id has a non-positive number" }
            require(listOf(file, mutatorName, original).none { it.isEmpty() }) { "mutant $id has an empty field" }
        }
    }

    private data class TestCase(val className: String, val name: String, val skipped: Boolean)

    private data class Evidence(val tests: Map<TestCase, Int>, val failedTests: List<String>)

    private data class GradleRun(val exitCode: Int?, val hits: Set<Int>)

    private data class TestRun(
        val outcome: Outcome,
        val tests: Map<TestCase, Int> = emptyMap(),
        val hits: Set<Int> = emptySet(),
    )
}
