package com.jsoizo.mutation

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TestResultsTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun combinesSuitesAndCountsRepeatedTests() {
        writeSuite(
            "B",
            """tests="3" skipped="1" failures="1"""",
            """
                <testcase classname="B" name="repeated"/>
                <testcase classname="B" name="repeated"><failure/></testcase>
                <testcase classname="B" name="ignored"><skipped/></testcase>
            """,
        )
        writeSuite("A", """tests="1" errors="1"""", """<testcase classname="C" name="broken"><error/></testcase>""")

        assertEquals(
            TestResults(
                tests = mapOf(
                    TestCase("C", "broken", skipped = false) to 1,
                    TestCase("B", "repeated", skipped = false) to 2,
                    TestCase("B", "ignored", skipped = true) to 1,
                ),
                failedTests = listOf("B.repeated", "C.broken"),
            ),
            readTestResults(directory),
        )
    }

    @Test
    fun rejectsSuiteCountsThatDifferFromTheTestCases() {
        val testCases = """
            <testcase classname="A" name="failed"><failure/></testcase>
            <testcase classname="A" name="broken"><error/></testcase>
            <testcase classname="A" name="ignored"><skipped/></testcase>
        """
        val counts = mapOf("tests" to 3, "skipped" to 1, "failures" to 1, "errors" to 1)
        for (name in counts.keys) {
            val attributes = (counts + (name to 2)).entries.joinToString(" ") { (key, value) -> """$key="$value"""" }
            writeSuite("A", attributes, testCases)

            val error = assertFailsWith<IllegalArgumentException>(name) { readTestResults(directory) }
            assertEquals("mismatched suite counts in TEST-A.xml", error.message)
        }
    }

    private fun writeSuite(name: String, attributes: String, testCases: String) =
        directory.resolve("TEST-$name.xml").writeText("<testsuite $attributes>$testCases</testsuite>")
}
