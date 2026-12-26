package com.jsoizo.mutation

import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

internal data class TestCase(val className: String, val name: String, val skipped: Boolean)

internal data class TestResults(val tests: Map<TestCase, Int>, val failedTests: List<String>)

internal sealed interface TestResultFiles {
    data class Valid(val results: TestResults) : TestResultFiles
    data class Invalid(val message: String) : TestResultFiles
}

internal fun deleteTestResults(directory: Path) = xmlFiles(directory).forEach { Files.delete(it) }

internal fun readTestResults(directory: Path, failFast: Boolean): TestResultFiles = try {
    TestResultFiles.Valid(parseTestResults(directory, failFast))
} catch (error: SAXException) {
    TestResultFiles.Invalid(error.reportMessage())
}

private fun parseTestResults(directory: Path, failFast: Boolean): TestResults {
    val parser = DocumentBuilderFactory.newDefaultInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }.newDocumentBuilder()
    parser.setErrorHandler(DefaultHandler())

    val records = xmlFiles(directory).flatMap { readSuite(parser, it) }
    val failures = records.filter { it.failure || it.error }
    val detections = if (failFast) failures.filterNot { it.interrupted }.ifEmpty { failures } else failures
    return TestResults(
        tests = records.groupingBy { it.testCase }.eachCount(),
        failedTests = detections.map { "${it.testCase.className}.${it.testCase.name}" }.sorted(),
    )
}

private data class TestRecord(val testCase: TestCase, val failure: Boolean, val error: Boolean, val interrupted: Boolean)

// The Kotlin Gradle plugin reports the test that was running when the Native test process stopped as failed.
// Kotlin 2.5 records a message, while 2.3 and 2.4 record only an unknown type.
private fun reportsInterruptedTest(result: Element): Boolean =
    "Test running process exited unexpectedly" in result.getAttribute("message") || result.getAttribute("type") == "Unknown"

private fun readSuite(parser: DocumentBuilder, path: Path): List<TestRecord> {
    val suite = parser.parse(path.toFile()).documentElement
    val children = suite.childElements().toList()
    if (suite.tagName != "testsuite" || children.any { it.tagName == "error" || it.tagName == "failure" }) {
        throw SAXException("invalid test suite in ${path.fileName}")
    }
    val records = children.filter { it.tagName == "testcase" }.map { element ->
        if (!element.hasAttribute("classname") || !element.hasAttribute("name")) {
            throw SAXException("missing classname or name attribute on testcase in ${path.fileName}")
        }
        val results = element.childElements().toList()
        val tags = results.map { it.tagName }.toSet()
        TestRecord(
            TestCase(element.getAttribute("classname"), element.getAttribute("name"), skipped = "skipped" in tags),
            failure = "failure" in tags,
            error = "error" in tags,
            interrupted = results.any(::reportsInterruptedTest),
        )
    }
    val counts = mapOf(
        "tests" to records.size,
        "skipped" to records.count { it.testCase.skipped },
        "failures" to records.count { it.failure },
        "errors" to records.count { it.error },
    )
    if (counts.any { (name, count) -> (suite.getAttributeNode(name)?.value ?: "0").toIntOrNull() != count }) {
        throw SAXException("mismatched suite counts in ${path.fileName}")
    }
    return records
}

private fun xmlFiles(directory: Path): List<Path> = try {
    Files.newDirectoryStream(directory, "*.xml").use { it.sorted() }
} catch (_: NoSuchFileException) {
    emptyList()
}

private fun Element.childElements(): Sequence<Element> =
    generateSequence(firstChild) { it.nextSibling }.filterIsInstance<Element>()
