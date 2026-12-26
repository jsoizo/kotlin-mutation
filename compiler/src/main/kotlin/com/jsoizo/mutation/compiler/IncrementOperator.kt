package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrSetField
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin

private val prefixChanges = listOf(
    ArithmeticChange(IrStatementOrigin.PREFIX_INCR, "++", "inc", "--", "dec"),
    ArithmeticChange(IrStatementOrigin.PREFIX_DECR, "--", "dec", "++", "inc"),
)

private val postfixChanges = listOf(
    ArithmeticChange(IrStatementOrigin.POSTFIX_INCR, "++", "inc", "--", "dec"),
    ArithmeticChange(IrStatementOrigin.POSTFIX_DECR, "--", "dec", "++", "inc"),
)

private val assignmentChanges = listOf(
    ArithmeticChange(IrStatementOrigin.PLUSEQ, "+=", "plus", "-=", "minus"),
    ArithmeticChange(IrStatementOrigin.MINUSEQ, "-=", "minus", "+=", "plus"),
    ArithmeticChange(IrStatementOrigin.MULTEQ, "*=", "times", "/=", "div"),
    ArithmeticChange(IrStatementOrigin.DIVEQ, "/=", "div", "*=", "times"),
    ArithmeticChange(IrStatementOrigin.PERCEQ, "%=", "rem", "*=", "times"),
)

internal val incrementOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrCall)?.let(::incrementMutant)) },
)

private fun MutationContext.incrementMutant(call: IrCall): Mutant? {
    fun mutant(
        mutatorName: MutatorName,
        changes: List<ArithmeticChange>,
        searchedRange: (whole: SourceRange) -> SourceRange,
    ): Mutant? {
        val change = changes.changeOf(call) ?: return null
        val changedFunction = counterpartOf(call, change.changedFunction) ?: return null
        val assignment = assignmentAround(call)
        // The range of the operation in `i++` covers only `++`, but an element around it covers all of `i++`
        val ranges = assignment.mapNotNull(::rangeOf).ifEmpty { return null }
        val range = SourceRange(ranges.minOf { it.start }, ranges.maxOf { it.end })
        val replacement = replaceToken(range, searchedRange(range), change.token, change.changedToken) ?: return null
        return Mutant(mutatorName, range, replacement) { current ->
            // By this origin, the JVM backend expects the operation as a direct child and casts it to IrCall
            assignment.forEach { it.assignmentOrigin = null }
            callInstead(call, changedFunction, current)
        }
    }
    return mutant(MutatorName.UpdateOperator, prefixChanges) { it.copy(end = it.start + 2) }
        ?: mutant(MutatorName.UpdateOperator, postfixChanges) { it.copy(start = it.end - 2) }
        ?: mutant(MutatorName.AssignmentOperator, assignmentChanges) { betweenOperands(call) }
}

/** Returns [call] and the elements around it that store its result and have the same origin. */
private fun MutationContext.assignmentAround(call: IrCall): List<IrElement> =
    generateSequence<IrElement>(call, ::parentOf)
        .takeWhile { it.assignmentOrigin == call.origin || it.coercedToUnit() != null }
        .toList()

private var IrElement.assignmentOrigin: IrStatementOrigin?
    get() = when (this) {
        is IrContainerExpression -> origin
        is IrSetValue -> origin
        is IrSetField -> origin
        is IrCall -> origin
        else -> null
    }
    set(value) = when (this) {
        is IrContainerExpression -> origin = value
        is IrSetValue -> origin = value
        is IrSetField -> origin = value
        is IrCall -> origin = value
        else -> Unit
    }
