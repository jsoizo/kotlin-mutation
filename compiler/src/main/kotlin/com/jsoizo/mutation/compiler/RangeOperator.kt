package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.FqName

private class RangeForm(val function: String, val token: String)

private val closed = RangeForm("rangeTo", "..")
private val halfOpen = RangeForm("rangeUntil", "..<")
private val until = RangeForm("until", "until")

private val rangeChanges = listOf(closed to halfOpen, halfOpen to closed, until to closed)

internal val rangeOperator = MutationOperator(
    id = "range",
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrCall)?.let(::rangeMutant)) },
)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.rangeMutant(call: IrCall): Mutant? {
    val function = call.symbol.owner
    val (original, changed) = rangeChanges.firstOrNull { (original) -> original.function == function.name.asString() } ?: return null
    if (original == until && function.fqNameWhenAvailable != FqName("kotlin.ranges.until")) return null
    val changedFunction = function.withSameSignature(changed.function) ?: return null

    val (left, right) = call.arguments.filterNotNull().takeIf { it.size == 2 } ?: return null
    // Only the operator notations are mutated, and the range of an explicit call starts after its receiver
    if (call.startOffset >= left.endOffset) return null
    val range = rangeOf(call) ?: return null
    val betweenOperands = SourceRange(left.endOffset, right.startOffset)
    val replaced = replaceToken(range, betweenOperands, original.token, changed.token) ?: return null

    val replacement = if (original == until && left is IrCall && left.symbol.owner.isInfix && left.startOffset == range.start) {
        val end = left.endOffset - range.start
        "(${replaced.take(end)})${replaced.drop(end)}"
    } else {
        replaced
    }
    return Mutant("RangeOperator", range, replacement) { current ->
        val operands = moveArgumentsToTemporaries(call)
        val changedCall = ir.irCall(changedFunction).apply {
            operands.forEachIndexed { index, operand -> arguments[index] = ir.irGet(operand) }
        }
        ir.irIfThenElse(call.type, select(), changedCall, current)
    }
}

/**
 * Finds the member [name] of the receiver's class that accepts the same argument and returns the same type.
 * Ranges of `Double` and other `Comparable` types have none, because `..` and `..<` return different types there.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrSimpleFunction.withSameSignature(name: String): IrSimpleFunctionSymbol? {
    val parameterTypes = parameters.map { it.type }
    val receiver = parameterTypes.firstOrNull() ?: return null
    if (receiver.classFqName?.parent() != FqName("kotlin")) return null
    return receiver.classOrNull?.owner?.declarations.orEmpty()
        .filterIsInstance<IrSimpleFunction>()
        .singleOrNull { it.name.asString() == name && it.returnType == returnType && it.parameters.map { p -> p.type } == parameterTypes }
        ?.symbol
}
