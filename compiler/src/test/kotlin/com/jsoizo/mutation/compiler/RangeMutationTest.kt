package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class RangeMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun skipsRangesWhoseTwoFormsHaveDifferentTypes() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                fun double(a: Double, b: Double) = a..b
                fun openDouble(a: Double, b: Double) = a..<b
                fun string(a: String, b: String) = a..b

                class Page(val number: Int) {
                    operator fun rangeTo(last: Page) = listOf(number, last.number)
                    operator fun rangeUntil(end: Page) = number
                }
                fun userDefined(a: Page, b: Page) = a..b
            """.trimIndent(),
        ).manifest

        assertEquals(emptyList(), manifest.changes())
    }

    @Test
    fun skipsUserDefinedUntilOnPrimitiveReceivers() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                infix fun Int.until(other: Int): IntRange = IntRange(other, this)
                fun custom(start: Int, end: Int) = start until end
                fun standard(a: UInt, b: UInt) = a until b
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("a until b" to "a .. b"), manifest.changes())
    }

    @Test
    fun skipsExplicitCalls() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                fun rangeTo(a: Int, b: Int) = a.rangeTo(b)
                fun until(a: Int, b: Int) = (a).until(b)
                fun infix(a: Int, b: Int) = (a) until (b)
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("(a) until (b)" to "(a) .. (b)"), manifest.changes())
    }
}
