package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.builders.irFalse
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irTrue
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen

internal val booleanLiteralOperator = MutationOperator(
    id = "boolean-literal",
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrConst)?.let(::booleanLiteralMutant)) },
)

private fun MutationContext.booleanLiteralMutant(literal: IrConst): Mutant? {
    val value = literal.value as? Boolean ?: return null
    val range = rangeOf(literal) ?: return null
    // A reference to a `const val` is a constant with the range of the reference
    if (textOf(range) != "$value" || !isWrittenOperand(literal)) return null

    return Mutant("BooleanLiteral", range, "${!value}") { current ->
        ir.irIfThenElse(literal.type, select(), if (value) ir.irFalse() else ir.irTrue(), current)
    }
}

private fun MutationContext.isWrittenOperand(literal: IrConst): Boolean = when (val parent = parentOf(literal)) {
    // A function can end with `while (true)` without a return, so leaving the loop is undefined behavior on Native
    is IrLoop -> parent.condition !== literal || literal.value == false
    is IrBranch -> parent.result === literal && !isShortCircuitResult(parent)
    else -> true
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
