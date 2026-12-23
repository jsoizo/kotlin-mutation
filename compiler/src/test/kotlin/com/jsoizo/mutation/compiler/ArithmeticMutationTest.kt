package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class ArithmeticMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun changesTheOperationAndKeepsTheEvaluationOrderAndResultType() {
        val program = compile(
            directory,
            operators = listOf("arithmetic"),
            jvm = """
                val evaluated = mutableListOf<String>()
                fun <T> seen(name: String, value: T): T { evaluated += name; return value }
                fun mixed(a: Int, b: Long): Long = seen("a", a) + seen("b", b)
                fun small(a: Byte, b: Short) = a - b
                fun negated(a: Byte) = -seen("c", a)
                fun main() {
                    println("mixed " + mixed(7, 2L))
                    println("small " + small(7, 2))
                    println("times " + 1.5 * seen("d", 2))
                    println("div " + seen("e", 7) / 2)
                    println("rem " + seen("f", 7) % 2)
                    println("negated " + negated(3))
                    println("evaluated " + evaluated.joinToString(""))
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("mixed 9", "small 5", "times 3.0", "div 3", "rem 1", "negated -3", "evaluated abdefc"),
            ("""seen("a", a) + seen("b", b)""" to """seen("a", a) - seen("b", b)""") to listOf("mixed 5"),
            ("a - b" to "a + b") to listOf("small 9"),
            ("""-seen("c", a)""" to """seen("c", a)""") to listOf("negated 3"),
            ("""1.5 * seen("d", 2)""" to """1.5 / seen("d", 2)""") to listOf("times 0.75"),
            ("""seen("e", 7) / 2""" to """seen("e", 7) * 2""") to listOf("div 14"),
            ("""seen("f", 7) % 2""" to """seen("f", 7) * 2""") to listOf("rem 14"),
        )
    }

    @Test
    fun changesOnlyOperatorsOnNumericPrimitives() {
        val manifest = compile(
            directory,
            operators = listOf("arithmetic"),
            jvm = """
                class Money(val amount: Int) { operator fun plus(other: Money) = Money(amount /* + */ + (other.amount)) }
                fun chain(a: Int) = a * 2 - -(a + 1)
                fun text(a: String, b: Int) = a + b
                fun chars(a: Char) = (a + 1) - 'a'
                fun unsigned(a: UInt) = a + 1u
                fun lists(a: List<Int>) = a + 1
                fun money(a: Money) = a + a
                fun named(a: Int) = a.plus(1).unaryMinus()
                fun literals() = listOf(-1, -1L, -1.5)
                const val SECONDS = 60 * 60
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "amount /* + */ + (other.amount)" to "amount /* + */ - (other.amount)",
                "a * 2" to "a / 2",
                "a * 2 - -(a + 1)" to "a * 2 + -(a + 1)",
                "-(a + 1)" to "(a + 1)",
                "a + 1" to "a - 1",
            ),
            manifest.changes(),
        )
    }
}
