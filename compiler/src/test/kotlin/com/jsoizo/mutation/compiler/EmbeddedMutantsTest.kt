package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irFalse
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.junit.jupiter.api.io.TempDir

class EmbeddedMutantsTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun eachMutantChangesOnlyItsOwnComparison() {
        val program = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                val evaluated = mutableListOf<String>()
                fun <T> seen(name: String, value: T): T { evaluated += name; return value }

                val initialized = seen("a", 1) < seen("b", 1)
                fun defaulted(c: Int, result: Boolean = c <= seen("c", 3)) = result
                open class Base(val fromSuper: Boolean)
                class Derived(d: Int) : Base(d > seen("d", 4)) {
                    val fromInit: Boolean
                    init { fromInit = d >= seen("e", 4) }
                }
                enum class Entry(val flag: Boolean) { ONLY(seen("f", 5) < 5) }
                inline fun inlined(g: Int, limit: () -> Int) = g < limit()
                val delegated by lazy { seen("h", 7) <= 7 }

                fun main() {
                    println("initializer " + initialized)
                    println("default " + defaulted(3))
                    val derived = Derived(4)
                    println("super " + derived.fromSuper)
                    println("init " + derived.fromInit)
                    println("enum " + Entry.ONLY.flag)
                    println("inline " + inlined(6) { seen("g", 6) })
                    println("delegate " + delegated)
                    println("lambda " + listOf(8).map { it > seen("i", 8) })
                    println("string " + (seen("j", "x") >= seen("k", "x")))
                    println("nested " + (false < (seen("l", 1) < seen("m", 1))))
                    println("evaluated " + evaluated.joinToString(""))
                }
            """.trimIndent(),
        )
        val original = listOf(
            "initializer false", "default true", "super false", "init true", "enum false",
            "inline false", "delegate true", "lambda [false]", "string true", "nested false",
            "evaluated abcdefghijklm",
        )
        val changedLines = listOf(
            """seen("a", 1) < seen("b", 1)""" to "initializer true",
            """c <= seen("c", 3)""" to "default false",
            """d > seen("d", 4)""" to "super true",
            """d >= seen("e", 4)""" to "init false",
            """seen("f", 5) < 5""" to "enum true",
            """g < limit()""" to "inline true",
            """seen("h", 7) <= 7""" to "delegate false",
            """it > seen("i", 8)""" to "lambda [true]",
            """seen("j", "x") >= seen("k", "x")""" to "string false",
            """false < (seen("l", 1) < seen("m", 1))""" to "nested true",
            """seen("l", 1) < seen("m", 1)""" to "nested true",
        )

        assertEquals(original, program.run(mutationId = null).output)
        val baseline = program.run(mutationId = 0)
        assertEquals(original, baseline.output)
        assertEquals(program.manifest.map { it.id }.toSet(), baseline.hits)
        assertEquals(
            changedLines.map { (comparison, changed) ->
                comparison to original.map { line -> if (line.substringBefore(' ') == changed.substringBefore(' ')) changed else line }
            },
            program.manifest.map { it.text("original") to program.run(it.id).output },
        )
    }

    @Test
    fun combinesEveryOperatorInNestedExpressions() {
        val program = compile(
            directory,
            jvm = """
                class Cart(val prices: IntArray, var visits: Int = 0) {
                    fun total(limit: Int, log: MutableList<String>, verbose: Boolean = false): Int {
                        var sum = 0
                        for (index in prices.indices) {
                            sum += prices[index] * 2 - if (prices[index]++ * 2 > limit + 1) visits++ else 0
                            if (verbose || sum > 9) log.add("sum " + (sum - 1))
                        }
                        return sum
                    }
                }
                fun main() {
                    val cart = Cart(intArrayOf(3, 4), visits = 1)
                    val log = mutableListOf<String>()
                    println("total " + cart.total(6, log))
                    println("cart " + cart.prices.toList() + cart.visits)
                    println("log " + log)
                }
            """.trimIndent(),
        )
        val original = listOf("total 13", "cart [4, 5]2", "log [sum 12]")
        assertEquals(original, program.run(mutationId = null).output)
        assertEquals(original, program.run(mutationId = 0).output)

        val outputs = program.manifest.associate { (it.text("original") to it.text("replacement")) to program.run(it.id).output }
        val expected = mapOf(
            ("false" to "true") to listOf("total 13", "cart [4, 5]2", "log [sum 5, sum 12]"),
            ("limit + 1" to "limit - 1") to listOf("total 11", "cart [4, 5]3", "log [sum 10]"),
            ("prices[index]++" to "prices[index]--") to listOf("total 13", "cart [2, 3]2", "log [sum 12]"),
            ("visits++" to "visits--") to listOf("total 13", "cart [4, 5]0", "log [sum 12]"),
            ("""log.add("sum " + (sum - 1))""" to "Unit") to listOf("total 13", "cart [4, 5]2", "log []"),
        )
        assertEquals(expected, outputs.filterKeys { it in expected })
    }

    @Test
    fun unboxesANullLeftOperandBeforeEvaluatingTheRightOne() {
        val program = compile(
            directory,
            jvm = """
                fun right(): Int { println("right"); return 3 }
                fun main() {
                    try {
                        println(Integer.getInteger("missing") < right())
                    } catch (e: NullPointerException) {
                        println("NullPointerException")
                    }
                }
            """.trimIndent(),
        )

        assertEquals(listOf("NullPointerException"), program.run(mutationId = null).output)
    }

    @Test
    fun selectsEachOfSeveralMutantsOnOneExpression() {
        val program = compile(
            directory,
            jvm = """
                fun less(name: String, a: () -> Int, b: () -> Int): String = name + (a() < b())
                fun main() {
                    val evaluated = mutableListOf<String>()
                    fun seen(name: String, value: Int): Int { evaluated += name; return value }
                    println(less("below ", { seen("a", 1) }, { seen("b", 2) }))
                    println(less("equal ", { seen("c", 2) }, { seen("d", 2) }))
                    println(less("above ", { seen("e", 3) }, { seen("f", 2) }))
                    println("evaluated " + evaluated.joinToString(""))
                }
            """.trimIndent(),
            plugin = testPlugin(directory, SeveralMutantsRegistrar::class),
        )

        fun output(below: Boolean, equal: Boolean, above: Boolean) =
            listOf("below $below", "equal $equal", "above $above", "evaluated abcdef")

        assertEquals(output(below = true, equal = false, above = false), program.run(mutationId = 0).output)
        assertEquals(
            listOf(
                "b() < a()" to output(below = false, equal = false, above = true),
                "a() <= b()" to output(below = true, equal = true, above = false),
                "false" to output(below = false, equal = false, above = false),
            ),
            program.manifest.map { it.text("replacement") to program.run(it.id).output },
        )
    }
}

private val swapOperands = testOperator("swap-operands", "b() < a()") { call, current ->
    val operands = moveArgumentsToTemporaries(call)
    val swapped = ir.irCall(call.symbol).apply {
        operands.reversed().forEachIndexed { index, operand -> arguments[index] = ir.irGet(operand) }
    }
    ir.irIfThenElse(current.type, select(), swapped, current)
}

private val alwaysFalse = testOperator("always-false", "false") { _, current ->
    ir.irIfThenElse(current.type, select(), ir.irFalse(), current)
}

private fun testOperator(
    id: String,
    replacement: String,
    embed: MutationBuilder.(call: IrCall, current: IrExpression) -> IrExpression,
) = MutationOperator(id, enabledByDefault = true) { expression ->
    if (expression is IrCall && expression.origin == IrStatementOrigin.LT) {
        listOf(Mutant("Test", checkNotNull(rangeOf(expression)), replacement) { current -> embed(expression, current) })
    } else {
        emptyList()
    }
}

// The boundary mutant is embedded both after and before another mutant
class SeveralMutantsRegistrar : TestOperatorsRegistrar(listOf(swapOperands, boundaryOperator, alwaysFalse))
