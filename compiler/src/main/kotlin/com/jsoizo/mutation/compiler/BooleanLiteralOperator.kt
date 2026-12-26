package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irFalse
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irTrue
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.types.isNullable

internal val booleanLiteralOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrConst)?.let(::booleanLiteralMutant)) },
)

private fun MutationContext.booleanLiteralMutant(literal: IrConst): Mutant? {
    val value = literal.value as? Boolean ?: return null
    val range = rangeOf(literal) ?: return null
    // A reference to a `const val` is a constant with the range of the reference
    if (textOf(range) != "$value" || !isWrittenOperand(literal) || isPartOfRequiredCheck(literal, value)) return null

    return Mutant(MutatorName.BooleanLiteral, range, "${!value}") { current ->
        ir.irIfThenElse(literal.type, select(), if (value) ir.irFalse() else ir.irTrue(), current)
    }
}

private fun MutationContext.isWrittenOperand(literal: IrConst): Boolean = when (val parent = parentOf(literal)) {
    // A function can end with `while (true)` without a return, so leaving the loop is undefined behavior on Native
    is IrLoop -> parent.condition !== literal || literal.value == false
    is IrBranch -> when {
        parent.result === literal -> !isShortCircuitResult(parent)
        parent.condition === literal -> isLeftShortCircuitOperand(parent) && !isConditionOfExhaustiveWhen(literal)
        else -> false
    }
    is IrCall -> !isConditionOfExhaustiveWhen(parent)
    else -> true
}

private fun MutationContext.isLeftShortCircuitOperand(branch: IrBranch): Boolean {
    val operation = parentOf(branch) as? IrWhen ?: return false
    return operation.origin in setOf(IrStatementOrigin.ANDAND, IrStatementOrigin.OROR) &&
        branch === operation.branches.first()
}

/** `a && b` compiles to `if (a) b else false`, and `a || b` to `if (a) true else b`, with the constant at the range of an operand. */
private fun MutationContext.isShortCircuitResult(branch: IrBranch): Boolean {
    val operation = parentOf(branch) as? IrWhen
    return when (operation?.origin) {
        IrStatementOrigin.ANDAND -> branch === operation.branches.last()
        IrStatementOrigin.OROR -> branch === operation.branches.first()
        else -> false
    }
}

/** In `when (a) { true -> 1; false -> 2 }`, a flipped literal would leave one value without a branch. */
private fun MutationContext.isConditionOfExhaustiveWhen(element: IrElement): Boolean {
    val branch = parentOf(element) as? IrBranch ?: return false
    val conditional = parentOf(branch) as? IrWhen ?: return false
    return when (conditional.origin) {
        // `true, null -> 1`
        IrStatementOrigin.OROR -> isConditionOfExhaustiveWhen(conditional)
        IrStatementOrigin.WHEN -> branch.condition === element && throwsWithoutMatch(conditional)
        else -> false
    }
}

/** The check can also be written as `x?.isNotEmpty() ?: false` or `x.isNullOrEmpty() == false`. */
private fun MutationContext.isPartOfRequiredCheck(literal: IrConst, value: Boolean): Boolean {
    val comparison = parentOf(literal) as? IrCall
    if (comparison?.origin == IrStatementOrigin.EQEQ || comparison?.origin == IrStatementOrigin.EXCLEQ) {
        val operand = comparison.arguments.first { it !== literal } ?: return false
        // `a == true` and `a == false` both show that a nullable `a` is not null
        return listOf(true, false).any {
            if (operand.type.isNullable()) breaksPossibleSmartCast(comparison, it) else breaksSmartCast(comparison, it)
        }
    }
    val elvis = parentOf(literal)?.let(::parentOf)?.let(::parentOf) as? IrBlock
    return elvis?.origin == IrStatementOrigin.ELVIS && breaksSmartCast(elvis, !value)
}
