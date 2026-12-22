package com.jsoizo.mutation

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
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

internal class MutationRunner {
    fun runTarget(
        target: String,
        instrumentedBuild: File,
        output: File,
        gradleCommand: List<String>,
        testTaskPath: String,
        timeoutSeconds: Int,
    ): TargetResult {
        val manifest = instrumentedBuild.resolve("mutation/$target.json").toPath()
        val resultsDirectory = instrumentedBuild.resolve("test-results/${target}Test").toPath()
        val logDirectory = output.resolve(target)
        val command = gradleCommand + listOf(testTaskPath, "--rerun")

        Files.deleteIfExists(manifest)
        val baseline = runTests(command, resultsDirectory, logDirectory, 0, timeoutSeconds)
        val sites = try {
            readManifest(manifest)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is JsonParseException) throw error
            val outcome = if (baseline.outcome.status == Status.PASSED) {
                baseline.outcome.copy(status = Status.ERROR, reason = "invalid manifest: ${error.message}")
            } else baselineResult(baseline, emptyList())
            return TargetResult(outcome, emptyList())
        }
        val baselineOutcome = baselineResult(baseline, sites)
        val outcomes = sites.map { mutant ->
            val outcome = when {
                baselineOutcome.status != Status.PASSED -> Outcome(baselineOutcome.status, "baseline did not pass")
                mutant.id in baseline.hits -> {
                    val run = runTests(command, resultsDirectory, logDirectory, mutant.id, timeoutSeconds)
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
        run.outcome.status == Status.FAILED -> run.outcome.copy(status = Status.ERROR, reason = "baseline tests failed")
        run.outcome.status != Status.PASSED -> run.outcome
        !sites.mapTo(mutableSetOf()) { it.id }.containsAll(run.hits) ->
            run.outcome.copy(status = Status.ERROR, reason = "baseline recorded hit IDs absent from manifest")
        else -> run.outcome
    }

    private fun readManifest(manifest: Path): List<MutationSite> {
        val contents = Files.readString(manifest).trim()
        require(contents.startsWith('[') && contents.endsWith(']')) { "expected an array of mutants" }

        val records = JsonReader(contents.reader()).use { reader ->
            reader.strictness = Strictness.STRICT
            val records = JsonParser.parseReader(reader)
            require(records.isJsonArray && reader.peek() == JsonToken.END_DOCUMENT) { "expected an array of mutants" }
            records.asJsonArray
        }
        val ids = mutableSetOf<Int>()
        return records.map { record ->
            require(record.isJsonObject) { "invalid mutant record or duplicate id" }
            val fields = record.asJsonObject
            val id = positiveInteger(fields["id"] as? JsonPrimitive)
            val file = string(fields["file"] as? JsonPrimitive)
            val line = positiveInteger(fields["line"] as? JsonPrimitive)
            val column = positiveInteger(fields["column"] as? JsonPrimitive)
            val endLine = positiveInteger(fields["endLine"] as? JsonPrimitive)
            val endColumn = positiveInteger(fields["endColumn"] as? JsonPrimitive)
            val mutatorName = string(fields["mutatorName"] as? JsonPrimitive)
            val original = string(fields["original"] as? JsonPrimitive)
            val replacement = string(fields["replacement"] as? JsonPrimitive)
            require(id != null && !file.isNullOrEmpty() && line != null && column != null &&
                endLine != null && endColumn != null && !mutatorName.isNullOrEmpty() && !original.isNullOrEmpty() &&
                replacement != null && ids.add(id)) { "invalid mutant record or duplicate id" }
            MutationSite(id, file, line, column, endLine, endColumn, mutatorName, original, replacement)
        }.sortedBy { it.id }
    }

    private fun positiveInteger(value: JsonPrimitive?): Int? =
        value?.takeIf { it.isNumber }?.asString?.toIntOrNull()?.takeIf { it > 0 }

    private fun string(value: JsonPrimitive?): String? = value?.takeIf { it.isString }?.asString

    private fun runTests(
        command: List<String>,
        resultsDirectory: Path,
        logDirectory: File,
        activeId: Int,
        timeoutSeconds: Int,
    ): TestRun {
        val log = logDirectory.resolve("$activeId.log")
        val outcome = Outcome(Status.ERROR, log = log.path)
        val hits = logDirectory.resolve("hits-${java.util.UUID.randomUUID()}").toPath()
        try {
            xmlFiles(resultsDirectory).forEach { Files.delete(it) }
            Files.createDirectories(logDirectory.toPath())
            val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log)
            Files.createDirectory(hits)
            builder.environment()["KOTLIN_MUTATION_ID"] = activeId.toString()
            builder.environment()["KOTLIN_MUTATION_HITS"] = hits.toAbsolutePath().toString()
            val process = builder.start()
            try {
                if (!process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)) {
                    terminate(process)
                    return TestRun(outcome.copy(status = Status.TIMEOUT, reason = "Gradle exceeded ${timeoutSeconds}s"))
                }
            } catch (interrupted: InterruptedException) {
                terminate(process)
                throw interrupted
            }

            val evidence = readTestResults(resultsDirectory)
            val exitCode = process.exitValue()
            val result = when {
                exitCode == 0 && evidence.failedTests.isEmpty() -> outcome.copy(status = Status.PASSED)
                exitCode == 1 && evidence.failedTests.isNotEmpty() ->
                    outcome.copy(status = Status.FAILED, failedTests = evidence.failedTests)
                else -> outcome.copy(reason = "Gradle exited with $exitCode, XML reported ${evidence.failedTests.size} failures")
            }
            val reached = Files.newDirectoryStream(hits).use { paths ->
                paths.map { it.fileName.toString().toInt() }.toSet()
            }
            return TestRun(result, evidence.tests, reached)
        } catch (error: Exception) {
            if (error !is IOException && error !is IllegalArgumentException && error !is SAXException) throw error
            return TestRun(outcome.copy(reason = error.message))
        } finally {
            hits.toFile().deleteRecursively()
        }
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
        val paths = xmlFiles(directory)
        require(paths.isNotEmpty()) { "test result XML is missing" }

        val parser = DocumentBuilderFactory.newDefaultInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }.newDocumentBuilder()
        parser.setErrorHandler(DefaultHandler())

        val tests = mutableMapOf<TestCase, Int>()
        val failedTests = mutableListOf<String>()
        for (path in paths) {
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
        require(tests.keys.any { !it.skipped }) { "no tests ran" }
        return Evidence(tests.toMap(), failedTests.sorted())
    }

    private fun mutantResult(run: TestRun, baseline: TestRun, activeId: Int): Outcome {
        val outcome = run.outcome
        return when {
            outcome.status.inconclusive -> outcome
            run.tests != baseline.tests -> outcome.copy(status = Status.ERROR, reason = "test inventory differs from baseline")
            run.hits != setOf(activeId) -> outcome.copy(
                status = Status.ERROR,
                reason = "expected hit for $activeId, found ${run.hits.sorted()}",
            )
            outcome.status == Status.FAILED -> outcome.copy(status = Status.KILLED)
            else -> outcome.copy(status = Status.SURVIVED)
        }
    }

    private fun Element.childElements(): Sequence<Element> =
        generateSequence(firstChild) { it.nextSibling }.filterIsInstance<Element>()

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
    )

    private data class TestCase(val className: String, val name: String, val skipped: Boolean)

    private data class Evidence(val tests: Map<TestCase, Int>, val failedTests: List<String>)

    private data class TestRun(
        val outcome: Outcome,
        val tests: Map<TestCase, Int> = emptyMap(),
        val hits: Set<Int> = emptySet(),
    )
}
