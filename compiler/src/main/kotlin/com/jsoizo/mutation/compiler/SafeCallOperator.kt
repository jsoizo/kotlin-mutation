package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin

internal val safeCallOperator = MutationOperator(
    id = "safe-call",
    enabledByDefault = true,
    find = { expression -> listOfNotNull(safeCallMutant(expression)) },
)

private fun MutationContext.safeCallMutant(expression: IrExpression): Mutant? {
    val safeCall = blockOfNullCheck(expression, IrStatementOrigin.SAFE_CALL) ?: return null
    if (isLeftOfNullCheck(safeCall)) return null
    val range = rangeOf(safeCall) ?: return null
    return Mutant("OptionalChaining", range, "null") { current -> treatAsNull(current) }
}
