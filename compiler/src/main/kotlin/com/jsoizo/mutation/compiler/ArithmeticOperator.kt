package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI

/** Replaces the operator [token] with [changedToken], which calls the function named [changedFunction]. */
internal class ArithmeticChange(
    val origin: IrStatementOrigin,
    val token: String,
    val changedToken: String,
    val changedFunction: String,
)

private val binaryChanges = listOf(
    ArithmeticChange(IrStatementOrigin.PLUS, "+", "-", "minus"),
    ArithmeticChange(IrStatementOrigin.MINUS, "-", "+", "plus"),
    ArithmeticChange(IrStatementOrigin.MUL, "*", "/", "div"),
    ArithmeticChange(IrStatementOrigin.DIV, "/", "*", "times"),
    ArithmeticChange(IrStatementOrigin.PERC, "%", "*", "times"),
)

internal val arithmeticOperator = MutationOperator(
    id = "arithmetic",
    enabledByDefault = true,
    find = { expression ->
        listOfNotNull((expression as? IrCall)?.let { binaryMutant(it) ?: unaryMinusMutant(it) })
    },
)

private fun MutationContext.binaryMutant(call: IrCall): Mutant? {
    val change = binaryChanges.firstOrNull { it.origin == call.origin } ?: return null
    val changedFunction = numericFunction(call.symbol, change.changedFunction) ?: return null
    val range = rangeOf(call) ?: return null
    val replacement = replaceToken(range, betweenOperands(call), change.token, change.changedToken) ?: return null
    return Mutant("ArithmeticOperator", range, replacement) { current -> callInstead(call, changedFunction, current) }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.unaryMinusMutant(call: IrCall): Mutant? {
    if (call.symbol.owner.name.asString() != "unaryMinus") return null
    // Kotlin folds `-1` but not `-1L`, so both are treated as literals
    if (call.arguments[0] is IrConst) return null
    val identity = numericFunction(call.symbol, "unaryPlus") ?: return null
    val range = rangeOf(call) ?: return null
    val replacement = replaceToken(range, SourceRange(range.start, range.start + 1), "-", "") ?: return null
    return Mutant("ArithmeticOperator", range, replacement.trimStart()) { current -> callInstead(call, identity, current) }
}

internal fun betweenOperands(call: IrCall): SourceRange =
    SourceRange(checkNotNull(call.arguments[0]).endOffset, checkNotNull(call.arguments[1]).startOffset)

/** Returns the function [name] with the same types as [original], if [original] is a member of a numeric primitive. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun MutationContext.numericFunction(original: IrSimpleFunctionSymbol, name: String): IrSimpleFunctionSymbol? {
    val receiver = original.owner.parent as? IrClass ?: return null
    val numericClasses = with(builtIns) { listOf(byteClass, shortClass, intClass, longClass, floatClass, doubleClass) }
    if (receiver.symbol !in numericClasses) return null
    return receiver.declarations.filterIsInstance<IrSimpleFunction>().singleOrNull { function ->
        function.name.asString() == name && function.returnType == original.owner.returnType &&
            function.parameters.map { it.type } == original.owner.parameters.map { it.type }
    }?.symbol
}
