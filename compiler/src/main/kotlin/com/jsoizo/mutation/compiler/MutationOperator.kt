package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBlockBuilder
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI

internal val mutationOperators = listOf(boundaryOperator)

internal class MutationOperator(
    val id: String,
    val mutatorName: String,
    val enabledByDefault: Boolean,
    val find: MutationContext.(IrExpression) -> List<Mutant>,
)

/** [embed] receives the expression as already wrapped by the other mutants of the same expression. */
internal class Mutant(
    val range: SourceRange,
    val replacement: String,
    val embed: MutationBuilder.(current: IrExpression) -> IrExpression,
)

internal data class SourceRange(val start: Int, val end: Int)

internal class MutationContext(val source: String, val builtIns: IrBuiltIns) {
    fun rangeOf(element: IrElement): SourceRange? =
        SourceRange(element.startOffset, element.endOffset)
            .takeIf { it.start >= 0 && it.end in it.start..source.length }

    fun textOf(range: SourceRange): String = source.substring(range.start, range.end)
}

internal class MutationBuilder(
    val ir: IrBlockBuilder,
    private val select: IrSimpleFunctionSymbol,
    private val id: Int,
) {
    fun select(): IrExpression = ir.irCall(select).apply { arguments[0] = ir.irInt(id) }

    /** Evaluates the arguments of [call] once, before every mutant of the expression, so that other calls can read them. */
    @OptIn(UnsafeDuringIrConstructionAPI::class)
    fun moveArgumentsToTemporaries(call: IrCall): List<IrVariable> = call.arguments.mapIndexed { index, argument ->
        // With the type of the argument, a null Integer from Java would fail only after the next argument is evaluated
        val type = call.symbol.owner.parameters[index].type
        ir.irTemporary(checkNotNull(argument), irType = type).also { call.arguments[index] = ir.irGet(it) }
    }
}
