package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class ConditionMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun keepsOneOfTwoOperandsWithTheSameText() {
        assertEquals(listOf("a && a" to "a"), changes("logical-operand", "fun same(a: Boolean) = a && a"))
    }

    @Test
    fun handlesBranchesWithManyValues() {
        val values = (1..60).joinToString()

        assertEquals(
            listOf(values to "false"),
            changes("condition", "fun f(x: Int) = when (x) { $values -> 1; else -> 2 }"),
        )
    }

    @Test
    fun skipsLoopsAndWhensWhereNothingElseCanMatch() {
        val changes = changes(
            "condition",
            """
                sealed interface Shape { object Dot : Shape; class Box(val size: Int) : Shape }
                enum class Light { RED, GREEN }
                fun loop(a: Boolean) { while (a) println() }
                fun sealedExpression(s: Shape) = when (s) { is Shape.Dot -> 0; is Shape.Box -> s.size }
                fun sealedStatement(s: Shape) { when (s) { is Shape.Dot -> println(); is Shape.Box -> println() } }
                fun enumExpression(l: Light) = when (l) { Light.RED -> 0; Light.GREEN -> 1 }
                fun enumStatement(l: Light) { when (l) { Light.RED -> println(); Light.GREEN -> println() } }
                fun booleanExpression(d: Boolean) = when (d) { true -> 0; false -> 1 }
            """,
        )

        assertEquals(emptyList(), changes)
    }

    @Test
    fun evaluatesTheConditionAndTheLeftOperandThatAMutantIgnores() {
        val program = compile(
            directory,
            operators = listOf("condition", "logical-operand"),
            jvm = """
                val evaluated = mutableListOf<String>()
                fun seen(name: String, value: Boolean): Boolean { evaluated += name; return value }
                fun print(name: String, value: Any) {
                    println(name + " " + value + " " + evaluated.joinToString(""))
                    evaluated.clear()
                }
                fun main() {
                    print("if", if (seen("a", true)) 1 else 2)
                    print("else", if (seen("b", false)) 1 else 2)
                    print("and", seen("c", true) && seen("d", false))
                    print("skippedAnd", seen("e", false) && seen("f", true))
                    print("or", seen("g", false) || seen("h", true))
                    print("skippedOr", seen("i", true) || seen("j", false))
                    print("chain", if (seen("k", false)) 1 else if (seen("l", true)) 2 else 3)
                    print("guard", when (val x: Any = "ab") { is String if seen("m", x.length > 1) -> 1; else -> 2 })
                }
            """.trimIndent(),
        )

        val outputs = program.manifest.map { it.text("replacement") to program.run(it.id).output }
        val original = listOf(
            "if 1 a", "else 2 b", "and false cd", "skippedAnd false e", "or true gh", "skippedOr true i", "chain 2 kl", "guard 1 m",
        )
        assertEquals(original, program.run(mutationId = 0).output)
        assertEquals(
            listOf(
                "false" to listOf("if 2 a"), "true" to emptyList(),
                "false" to emptyList(), "true" to listOf("else 1 b"),
                """seen("c", true)""" to listOf("and true c"), """seen("d", false)""" to emptyList(),
                """seen("e", false)""" to emptyList(), """seen("f", true)""" to listOf("skippedAnd true ef"),
                """seen("g", false)""" to listOf("or false g"), """seen("h", true)""" to emptyList(),
                """seen("i", true)""" to emptyList(), """seen("j", false)""" to listOf("skippedOr false ij"),
                "false" to emptyList(), "true" to listOf("chain 1 k"), "false" to listOf("chain 3 kl"), "true" to emptyList(),
                "false" to listOf("guard 2 m"),
            ),
            outputs.map { (replacement, output) -> replacement to output - original.toSet() },
        )
    }

    @Test
    fun reachesAMutantOnlyWhenItCanChangeTheResult() {
        val program = compile(
            directory,
            operators = listOf("condition", "logical-operand"),
            jvm = """
                fun results(yes: Boolean, no: Boolean, other: Boolean) = listOf(
                    if (yes) 1 else 2, if (no) 1 else 2,
                    when { yes -> 1; else -> 2 }, when { no -> 1; else -> 2 },
                    yes && other, no && other,
                    yes || other, no || other,
                )
                fun main() = println(results(yes = true, no = false, other = true))
            """.trimIndent(),
        )

        val hits = program.run(mutationId = 0).hits
        assertEquals(
            listOf(
                "yes" to "false", "no" to "true",
                "yes" to "false",
                "yes && other" to "yes", "no && other" to "other",
                "yes || other" to "other", "no || other" to "no",
            ),
            program.manifest.filter { it.id in hits }.changes(),
        )
    }

    @Test
    fun doesNotNegateConditionsAndOperands() {
        val changes = changes(
            "negation",
            """
                fun conditions(a: Int, b: Any, l: List<Int>) {
                    if (a == 1) println() else if (!l.isEmpty()) println()
                    if (!(a == 2)) println()
                    when { a != 3 -> println() }
                    when (b) { 1, 2 -> println(); is String -> println(); !in l -> println() }
                }
                fun operands(a: Int, b: Any, l: List<Int>) = a == 4 && (b !is String || !l.isEmpty()) && a in l
                fun insideOperands(a: Int, l: List<Int>) = a > 5 && l.any { it == 5 }
            """,
        )

        assertEquals(listOf("it == 5" to "it != 5"), changes)
    }

    private fun changes(operator: String, jvm: String) =
        compile(directory, operators = listOf(operator), jvm = jvm.trimIndent()).manifest.changes()
}
