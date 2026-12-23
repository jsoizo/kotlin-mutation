package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrClassifierSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI

private class Comparison(
    val origin: IrStatementOrigin,
    val token: String,
    val functions: (IrBuiltIns) -> Map<IrClassifierSymbol, IrSimpleFunctionSymbol>,
)

private val less = Comparison(IrStatementOrigin.LT, "<", IrBuiltIns::lessFunByOperandType)
private val lessOrEqual = Comparison(IrStatementOrigin.LTEQ, "<=", IrBuiltIns::lessOrEqualFunByOperandType)
private val greater = Comparison(IrStatementOrigin.GT, ">", IrBuiltIns::greaterFunByOperandType)
private val greaterOrEqual = Comparison(IrStatementOrigin.GTEQ, ">=", IrBuiltIns::greaterOrEqualFunByOperandType)

private val boundaryChanges = listOf(
    less to lessOrEqual,
    lessOrEqual to less,
    greater to greaterOrEqual,
    greaterOrEqual to greater,
)

internal val boundaryOperator = MutationOperator(
    id = "boundary",
    mutatorName = "EqualityOperator",
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrCall)?.let(::boundaryMutant)) },
)

private fun MutationContext.boundaryMutant(call: IrCall): Mutant? {
    val (original, changed) = boundaryChanges.firstOrNull { (original) -> original.origin == call.origin } ?: return null
    val operandType = original.functions(builtIns).entries.firstOrNull { it.value == call.symbol }?.key ?: return null
    val changedFunction = changed.functions(builtIns).getValue(operandType)

    val range = rangeOf(call) ?: return null
    val (left, right) = call.sourceOperands() ?: return null
    val operatorStart = source.operatorOffset(original.token, left.endOffset, right.startOffset) ?: return null
    val replacement = textOf(range.copy(end = operatorStart)) + changed.token +
        textOf(range.copy(start = operatorStart + original.token.length))

    return Mutant(range, replacement) { current ->
        val operands = moveArgumentsToTemporaries(call)
        val changedCall = ir.irCall(changedFunction).apply {
            operands.forEachIndexed { index, operand -> arguments[index] = ir.irGet(operand) }
        }
        ir.irIfThenElse(ir.context.irBuiltIns.booleanType, select(), changedCall, current)
    }
}

/** `a < b` on a non-primitive type compiles to `less(a.compareTo(b), 0)`, where both calls have the origin of `<`. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.sourceOperands(): Pair<IrExpression, IrExpression>? {
    val left = arguments[0] ?: return null
    val right = arguments[1] ?: return null
    if (left !is IrCall || left.origin != origin) return left to right

    fun argumentOf(kind: IrParameterKind) =
        left.symbol.owner.parameters.singleOrNull { it.kind == kind }?.let { left.arguments[it] }
    val receiver = argumentOf(IrParameterKind.ExtensionReceiver) ?: argumentOf(IrParameterKind.DispatchReceiver) ?: return null
    val argument = argumentOf(IrParameterKind.Regular) ?: return null
    return receiver to argument
}

private tailrec fun String.operatorOffset(token: String, index: Int, endIndex: Int, commentDepth: Int = 0): Int? = when {
    index !in 0..<endIndex -> null
    startsWith("/*", index) -> operatorOffset(token, index + 2, endIndex, commentDepth + 1)
    commentDepth > 0 && startsWith("*/", index) -> operatorOffset(token, index + 2, endIndex, commentDepth - 1)
    commentDepth > 0 -> operatorOffset(token, index + 1, endIndex, commentDepth)
    startsWith("//", index) ->
        operatorOffset(token, indexOf('\n', index).takeIf { it >= 0 } ?: endIndex, endIndex)
    this[index] in "<>" -> index.takeIf { substring(index, endIndex).takeWhile { it in "<>=" } == token }
    else -> operatorOffset(token, index + 1, endIndex)
}
