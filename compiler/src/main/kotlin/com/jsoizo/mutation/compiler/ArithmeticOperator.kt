package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.isSubtypeOf

/** Replaces the operator [token], which calls [function], with [changedToken], which calls [changedFunction]. */
internal class ArithmeticChange(
    val origin: IrStatementOrigin,
    val token: String,
    val function: String,
    val changedToken: String,
    val changedFunction: String,
)

/** The origin alone is not enough, because a call of `plusAssign` also has the origin of `+=`. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun List<ArithmeticChange>.changeOf(call: IrCall): ArithmeticChange? =
    firstOrNull { it.origin == call.origin && it.function == call.symbol.owner.name.asString() }

private val binaryChanges = listOf(
    ArithmeticChange(IrStatementOrigin.PLUS, "+", "plus", "-", "minus"),
    ArithmeticChange(IrStatementOrigin.MINUS, "-", "minus", "+", "plus"),
    ArithmeticChange(IrStatementOrigin.MUL, "*", "times", "/", "div"),
    ArithmeticChange(IrStatementOrigin.DIV, "/", "div", "*", "times"),
    ArithmeticChange(IrStatementOrigin.PERC, "%", "rem", "*", "times"),
)

internal val arithmeticOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression ->
        listOfNotNull((expression as? IrCall)?.let { binaryMutant(it) ?: unaryMinusMutant(it) })
    },
)

private fun MutationContext.binaryMutant(call: IrCall): Mutant? {
    val change = binaryChanges.changeOf(call) ?: return null
    val changedFunction = counterpartOf(call, change.changedFunction) ?: return null
    val range = rangeOf(call) ?: return null
    val replacement = replaceToken(range, betweenOperands(call), change.token, change.changedToken) ?: return null
    return Mutant(MutatorName.ArithmeticOperator, range, replacement) { current -> callInstead(call, changedFunction, current) }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.unaryMinusMutant(call: IrCall): Mutant? {
    val function = call.symbol.owner
    if (function.name.asString() != "unaryMinus") return null
    val operand = call.operatorReceiver() ?: return null
    // Kotlin folds `-1` but not `-1L`, so both are treated as literals
    if (operand is IrConst) return null
    val index = call.arguments.indexOf(operand)
    val hasResultType = operand.type.isSubtypeOf(call.type, typeSystem)
    val isWidened = function.parent in listOf(builtIns.byteClass.owner, builtIns.shortClass.owner)
    val widening = if (isWidened) counterpartOf(call, "unaryPlus") else null
    if (!hasResultType && widening == null) return null

    val range = rangeOf(call) ?: return null
    val replacement = replaceToken(range, SourceRange(range.start, range.start + 1), "-", "") ?: return null
    return Mutant(MutatorName.ArithmeticOperator, range, replacement.trimStart()) { current ->
        if (widening != null) callInstead(call, widening, current) else useInstead(call, index, current)
    }
}

internal fun betweenOperands(call: IrCall): SourceRange =
    SourceRange(checkNotNull(call.operatorReceiver()).endOffset, checkNotNull(call.operatorArgument()).startOffset)
