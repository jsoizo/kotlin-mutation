package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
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
    fun leavesOutOnlyExcludedOperators() {
        val manifest = compile(
            directory,
            excludedOperators = listOf("arithmetic"),
            jvm = "fun f(a: Int, b: Int) = a + b < 0",
        ).manifest

        assertEquals(listOf("a + b < 0" to "a + b <= 0"), manifest.changes())
    }

    @Test
    @UsesTestPlugin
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

private val swapOperands = testOperator("b() < a()") { call, current ->
    val operands = moveArgumentsToTemporaries(call)
    val swapped = ir.irCall(call.symbol).apply {
        operands.reversed().forEachIndexed { index, operand -> arguments[index] = operand?.let(ir::irGet) }
    }
    ir.irIfThenElse(current.type, select(), swapped, current)
}

private val alwaysFalse = testOperator("false") { _, current ->
    ir.irIfThenElse(current.type, select(), ir.irFalse(), current)
}

private fun testOperator(
    replacement: String,
    embed: MutationBuilder.(call: IrCall, current: IrExpression) -> IrExpression,
) = MutantFinder(enabledByDefault = true) { expression ->
    if (expression is IrCall && expression.origin == IrStatementOrigin.LT) {
        listOf(Mutant(MutatorName.EqualityOperator, checkNotNull(rangeOf(expression)), replacement) { current -> embed(expression, current) })
    } else {
        emptyList()
    }
}

// The boundary mutant is embedded both after and before another mutant
class SeveralMutantsRegistrar : TestOperatorsRegistrar(listOf(swapOperands, boundaryOperator, alwaysFalse))
