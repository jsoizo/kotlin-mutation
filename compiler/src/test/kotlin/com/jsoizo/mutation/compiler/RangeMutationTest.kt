package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class RangeMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun recordsRangeAndTextOfTheMutatedExpression() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                fun closed(a: Int, b: Int) = (a)..(b)
                fun open(a: Int, b: Int) = a /* .. */ ..< b
                fun infix(until: Int, b: Int) = (until) until b
                fun loop(a: List<Int>) { for (i in 0 until a.size step 2) println(i) }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 30, 1, 38, "(a)..(b)", "(a)..<(b)", mutatorName = "RangeOperator"),
                record(2, 2, 28, 2, 44, "a /* .. */ ..< b", "a /* .. */ .. b", mutatorName = "RangeOperator"),
                record(3, 3, 33, 3, 48, "(until) until b", "(until) .. b", mutatorName = "RangeOperator"),
                record(4, 4, 36, 4, 50, "0 until a.size", "0 .. a.size", mutatorName = "RangeOperator"),
            ),
            manifest,
        )
    }

    @Test
    fun switchesOnlyWhenBothFormsHaveTheSameType() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                fun long(a: Long, b: Long) = a..b
                fun mixedTypes(a: Int, b: Long) = a until b
                fun byte(a: Byte, b: Byte) = a..<b
                fun char(a: Char, b: Char) = a..b
                fun uInt(a: UInt, b: UInt) = a until b
                fun uLong(a: ULong, b: ULong) = a..<b
                fun double(a: Double, b: Double) = a..b
                fun openDouble(a: Double, b: Double) = a..<b
                fun string(a: String, b: String) = a..b

                class Page(val number: Int) {
                    operator fun rangeTo(last: Page) = number..last.number
                    operator fun rangeUntil(end: Page) = number..<end.number
                }
                fun userDefined(a: Page, b: Page) = a..b
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "a..b" to "a..<b",
                "a until b" to "a .. b",
                "a..<b" to "a..b",
                "a..b" to "a..<b",
                "a until b" to "a .. b",
                "a..<b" to "a..b",
                "number..last.number" to "number..<last.number",
                "number..<end.number" to "number..end.number",
            ),
            manifest.changes(),
        )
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

    @Test
    fun findsTheWholeUntilToken() {
        val manifest = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                import kotlin.ranges.until as untilEnd
                import kotlin.ranges.until

                fun shift(a: Int, b: Int) = a shl 1 until b
                fun alias(a: Int, b: Int) = a untilEnd b
                fun escaped(a: Int, b: Int) = a `until` b
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("a shl 1 until b" to "(a shl 1) .. b", "a `until` b" to "a .. b"), manifest.changes())
    }

    @Test
    fun changesOnlyTheEndOfTheRange() {
        val program = compile(
            directory,
            operators = listOf("range"),
            jvm = """
                val evaluated = mutableListOf<String>()
                fun <T> seen(name: String, value: T): T { evaluated += name; return value }

                fun main() {
                    print("for"); for (i in seen("a", 0)..seen("b", 2)) print(" ${'$'}i"); println()
                    print("step"); for (i in seen("c", 0) until seen("d", 4) step seen("e", 2)) print(" ${'$'}i"); println()
                    print("reversed"); for (i in (seen("f", 0)..<seen("g", 2)).reversed()) print(" ${'$'}i"); println()
                    print("nested"); for (i in 1 downTo 0) for (j in 0..i) print(" ${'$'}j"); println()
                    print("empty"); for (i in 3 until seen("h", 3)) print(" ${'$'}i"); println()
                    print("maximum"); for (i in Int.MAX_VALUE - 1..Int.MAX_VALUE) print(" ${'$'}i"); println()
                    print("minimum"); for (i in Int.MIN_VALUE until Int.MIN_VALUE) print(" ${'$'}i"); println()
                    print("unsigned"); for (i in UInt.MAX_VALUE - 1u..UInt.MAX_VALUE) print(" ${'$'}i"); println()
                    println("in " + (seen("k", 3) in seen("i", 0)..seen("j", 3L)))
                    println("notIn " + (seen("n", 'c') !in seen("l", 'a')..<seen("m", 'c')))
                    val stored = seen("o", 1)..seen("p", 3)
                    println("stored " + stored.sum())
                    println("evaluated " + evaluated.joinToString(""))
                }
            """.trimIndent(),
        )
        val original = listOf(
            "for 0 1 2", "step 0 2", "reversed 1 0", "nested 0 1 0", "empty", "maximum 2147483646 2147483647", "minimum",
            "unsigned 4294967294 4294967295", "in true", "notIn true", "stored 6", "evaluated abcdefghijklmnop",
        )

        assertEquals(
            listOf(
                """seen("a", 0)..seen("b", 2) → seen("a", 0)..<seen("b", 2)""" to listOf("for 0 1"),
                """seen("c", 0) until seen("d", 4) → seen("c", 0) .. seen("d", 4)""" to listOf("step 0 2 4"),
                """seen("f", 0)..<seen("g", 2) → seen("f", 0)..seen("g", 2)""" to listOf("reversed 2 1 0"),
                "0..i → 0..<i" to listOf("nested 0"),
                """3 until seen("h", 3) → 3 .. seen("h", 3)""" to listOf("empty 3"),
                "Int.MAX_VALUE - 1..Int.MAX_VALUE → Int.MAX_VALUE - 1..<Int.MAX_VALUE" to listOf("maximum 2147483646"),
                "Int.MIN_VALUE until Int.MIN_VALUE → Int.MIN_VALUE .. Int.MIN_VALUE" to listOf("minimum -2147483648"),
                "UInt.MAX_VALUE - 1u..UInt.MAX_VALUE → UInt.MAX_VALUE - 1u..<UInt.MAX_VALUE" to listOf("unsigned 4294967294"),
                """seen("i", 0)..seen("j", 3L) → seen("i", 0)..<seen("j", 3L)""" to listOf("in false"),
                """seen("l", 'a')..<seen("m", 'c') → seen("l", 'a')..seen("m", 'c')""" to listOf("notIn false"),
                """seen("o", 1)..seen("p", 3) → seen("o", 1)..<seen("p", 3)""" to listOf("stored 3"),
            ),
            program.changedLines(original),
        )
    }
}
