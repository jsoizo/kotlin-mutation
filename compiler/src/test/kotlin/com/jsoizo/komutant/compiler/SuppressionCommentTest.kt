package com.jsoizo.komutant.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.io.TempDir

private const val TRIPLE_QUOTE = "\"\"\""

class SuppressionCommentTest {
    @TempDir lateinit var directory: File

    private fun compilationErrors(source: String): List<String> {
        val failure = assertFailsWith<AssertionError> { compile(directory, jvm = source) }
        return failure.message.orEmpty().lines().filter { ": error: " in it }.map { it.substringAfterLast('/') }
    }

    @Test
    fun suppressesOnlyMutantsThatStartOnTheNextLineWithCode() {
        val program =
            compile(
                directory,
                jvm =
                    """
                    fun main() {
                        val a = 1
                        val b = 1
                        // komutant: disable-next-line

                        // The bound is checked elsewhere
                        /* and
                           here */ val first = a < b
                        val second = a < b
                        val third = a < pick(
                            // komutant: disable-next-line
                            a < b
                        )
                        println("first " + first)
                        println("second " + second)
                        println("third " + third)
                    }

                    fun pick(large: Boolean) = if (large) 2 else 1
                    """
                        .trimIndent(),
                operators = listOf("boundary"),
            )

        val argument = "pick(\n        // komutant: disable-next-line\n        a < b\n    )"
        program.assertMutantOutputs(
            listOf("first false", "second false", "third false"),
            ("a < b" to "a <= b") to listOf("second true"),
            ("a < $argument" to "a <= $argument") to listOf("third true"),
        )
        assertEquals(listOf("Jvm.kt:8 a <= b", "Jvm.kt:12 a <= b"), program.suppressedMutations)
    }

    @Test
    fun suppressesOnlyTheListedOperators() {
        val program =
            compile(
                directory,
                jvm =
                    """
                    // komutant: disable-next-line boundary ,arithmetic
                    fun listed(a: Int, b: Int) = if (a + 1 < b) 1 else 2

                    // komutant: disable-next-line boundary
                    // komutant: disable-next-line condition
                    fun added(a: Int, b: Int) = if (a + 1 < b) 1 else 2
                    """
                        .trimIndent(),
            )

        assertEquals(
            listOf("a + 1 < b" to "false", "a + 1 < b" to "true", "a + 1" to "a - 1"),
            program.manifest.changes(),
        )
        assertEquals(listOf(1, 2, 3), program.manifest.map { it.id })
        assertEquals(
            listOf(
                "Jvm.kt:2 a + 1 <= b",
                "Jvm.kt:2 a - 1",
                "Jvm.kt:6 a + 1 <= b",
                "Jvm.kt:6 false",
                "Jvm.kt:6 true",
            ),
            program.suppressedMutations.sorted(),
        )
    }

    @Test
    fun doesNotLetAnotherOperatorTakeTheSuppressedSite() {
        val program =
            compile(
                directory,
                jvm =
                    """
                    // komutant: disable-next-line condition
                    fun pick(a: Int, b: Int) = if (a == b) 1 else 2
                    """
                        .trimIndent(),
                operators = listOf("condition", "negation"),
            )

        assertEquals(emptyList(), program.manifest.changes())
        assertEquals(listOf("Jvm.kt:2 false", "Jvm.kt:2 true"), program.suppressedMutations)
    }

    @Test
    fun readsOnlyLineComments() {
        val program =
            compile(
                directory,
                jvm =
                    """
                    /* // komutant: disable-next-line */
                    fun afterBlockComment(a: Int, b: Int) = a < b
                    /** // komutant: disable-next-line */
                    fun afterDocumentation(a: Int, b: Int) = a < b
                    val text = "// komutant: disable-next-line"
                    fun afterString(a: Int, b: Int) = a < b
                    val raw = $TRIPLE_QUOTE
                        // komutant: disable-next-line
                        ${'$'}{1 < 2} $TRIPLE_QUOTE
                    fun before(a: Int, b: Int) = a < b // komutant: disable-next-line
                    fun after(a: Int, b: Int) = a < b
                    // komutant: disable-next-line
                    """
                        .trimIndent(),
                operators = listOf("boundary"),
            )

        assertEquals(listOf("2", "4", "6", "9", "10"), program.manifest.map { it.text("line") })
        assertEquals(listOf("Jvm.kt:11 a <= b"), program.suppressedMutations)
    }

    @Test
    fun findsTheLineInFilesWithWindowsLineBreaksAndAByteOrderMark() {
        val source =
            """
            // komutant: disable-next-line boundary

            fun suppressed(a: Int, b: Int) = a < b
            fun kept(a: Int, b: Int) = b < a
            """
                .trimIndent()
        val program = compile(directory, jvm = "\uFEFF" + source.replace("\n", "\r\n"), operators = listOf("boundary"))

        assertEquals(listOf("b < a" to "b <= a"), program.manifest.changes())
        assertEquals(listOf("Jvm.kt:3 a <= b"), program.suppressedMutations)
    }

    @Test
    fun failsTheCompilationForEveryInvalidComment() {
        val source =
            """
            // komutant: disable-next-line boundry
            val a = 1
                // komutant: disable-next-line boundary,
            val b = 1 // komutant: disable-next-lines
            //komutant: disable-next-line boundary arithmetic
            """
                .trimIndent()

        assertEquals(
            listOf(
                "Jvm.kt:1:1: error: unknown mutation operator 'boundry' in 'komutant: disable-next-line boundry'",
                "Jvm.kt:3:5: error: empty mutation operator ID in 'komutant: disable-next-line boundary,'",
                "Jvm.kt:4:11: error: expected 'disable-next-line' after 'komutant:', but found 'disable-next-lines'",
                "Jvm.kt:5:1: error: unknown mutation operator 'boundary arithmetic' in " +
                    "'komutant: disable-next-line boundary arithmetic'",
            ),
            compilationErrors("\uFEFF" + source.replace("\n", "\r\n")),
        )
    }

    @Test
    fun ignoresInvalidCommentsInExcludedFiles() {
        val program = compile(directory, jvm = "// komutant: disable\nval a = 1 < 2", excludedFiles = listOf("Jvm.kt"))

        assertEquals(emptyList(), program.manifest)
    }
}
