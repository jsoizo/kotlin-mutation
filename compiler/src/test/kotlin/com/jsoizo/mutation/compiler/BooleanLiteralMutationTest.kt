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
    fun skipsConstantsOfTheCompilerAndEndlessLoops() {
        val manifest = compile(
            directory,
            operators = listOf("boolean-literal"),
            jvm = """
                const val ENABLED = true
                fun reference() = ENABLED
                fun operands(a: Boolean, b: Boolean) = a && b || a
                fun rightOperands(a: Boolean) = (a || true) && false
                fun alternatives(a: Boolean?) = when (a) { true, false -> 1; else -> 2 }
                fun endless(): Int { while (true) { return 1 } }
                fun endlessAfterBody(): Int { do { return 1 } while (true) }
                fun once() { do { } while (false) }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 4, 39, 4, 43, "true", "false", mutatorName = "BooleanLiteral"),
                record(2, 4, 48, 4, 53, "false", "true", mutatorName = "BooleanLiteral"),
                record(3, 5, 44, 5, 48, "true", "false", mutatorName = "BooleanLiteral"),
                record(4, 5, 50, 5, 55, "false", "true", mutatorName = "BooleanLiteral"),
                record(5, 8, 28, 8, 33, "false", "true", mutatorName = "BooleanLiteral"),
            ),
            manifest,
        )
    }
}
