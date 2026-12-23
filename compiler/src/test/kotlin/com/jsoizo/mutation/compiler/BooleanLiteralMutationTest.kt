package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class BooleanLiteralMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun flipsLiteralsWrittenInTheSource() {
        val program = compile(
            directory,
            operators = listOf("boolean-literal"),
            jvm = """
                fun argument(quoted: Boolean = false) = quoted
                fun boxed(): Any = true
                fun branch(c: Boolean) = if (c) false else true
                fun matched(c: Boolean?) = when (c) { true, null -> 1; else -> 2 }
                fun main() {
                    println("argument " + argument())
                    println("boxed " + boxed())
                    println("then " + branch(true))
                    println("else " + branch(false))
                    println("matched " + listOf(null, false).map { matched(it) })
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("argument false", "boxed true", "then false", "else true", "matched [1, 2]"),
            ("false" to "true") to listOf("argument true"),
            ("true" to "false") to listOf("boxed false"),
            ("false" to "true") to listOf("then true"),
            ("true" to "false") to listOf("else false"),
            ("true" to "false") to listOf("matched [1, 1]"),
            ("true" to "false") to listOf("then true"),
            ("false" to "true") to listOf("else false"),
            ("false" to "true") to listOf("matched [1, 1]"),
        )
    }

    @Test
    fun flipsWrittenLeftShortCircuitOperands() {
        val program = compile(
            directory,
            operators = listOf("boolean-literal"),
            jvm = """
                fun and(value: Boolean) = true && value
                fun or(value: Boolean) = false || value
                fun main() {
                    println("and " + and(1 < 2))
                    println("or " + or(1 > 2))
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("and true", "or false"),
            ("true" to "false") to listOf("and false"),
            ("false" to "true") to listOf("or true"),
        )
    }

    @Test
    fun flipsWhenConstantsWithAUserDefinedFallback() {
        val program = compile(
            directory,
            operators = listOf("boolean-literal"),
            jvm = """
                fun noWhenBranchMatchedException() = 2
                fun branch(value: Boolean) = when (value) { true -> 1; else -> noWhenBranchMatchedException() }
                fun main() = println("branch " + branch(1 < 2))
            """.trimIndent(),
        )

        program.assertMutantOutputs(listOf("branch 1"), ("true" to "false") to listOf("branch 2"))
    }

    @Test
    fun skipsConstantsOfTheCompilerAndEndlessLoops() {
        val manifest = compile(
            directory,
            operators = listOf("boolean-literal"),
            jvm = """
                annotation class Marker(val enabled: Boolean = true)
                const val ENABLED = true
                @Marker fun reference() = ENABLED
                fun operands(a: Boolean, b: Boolean) = a && b || a
                fun rightOperands(a: Boolean) = (a || true) && false
                fun alternatives(a: Boolean?) = when (a) { true, false -> 1; else -> 2 }
                fun exhaustive(a: Boolean) = when (a) { true -> 1; false -> 2 }
                fun exhaustiveComma(a: Boolean?) = when (a) { true, null -> 1; false -> 2 }
                fun exhaustiveStatement(a: Boolean) { when (a) { true -> println(1); false -> println(2) } }
                fun exhaustiveResult(a: Boolean) = when (a) { true -> 1 to true; false -> 1 to a }
                fun endless(): Int { while (true) { return 1 } }
                fun endlessAfterBody(): Int { do { return 1 } while (true) }
                fun once() { do { } while (false) }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 5, 39, 5, 43, "true", "false", mutatorName = "BooleanLiteral"),
                record(2, 5, 48, 5, 53, "false", "true", mutatorName = "BooleanLiteral"),
                record(3, 6, 44, 6, 48, "true", "false", mutatorName = "BooleanLiteral"),
                record(4, 6, 50, 6, 55, "false", "true", mutatorName = "BooleanLiteral"),
                record(5, 10, 60, 10, 64, "true", "false", mutatorName = "BooleanLiteral"),
                record(6, 13, 28, 13, 33, "false", "true", mutatorName = "BooleanLiteral"),
            ),
            manifest,
        )
    }
}
