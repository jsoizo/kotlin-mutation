package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class ArithmeticMutationTest {
    @TempDir
    lateinit var directory: File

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
