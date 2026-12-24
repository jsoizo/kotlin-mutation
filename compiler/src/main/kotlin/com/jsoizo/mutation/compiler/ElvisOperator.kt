package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin

internal val elvisOperator = MutationOperator(
    id = "elvis",
    enabledByDefault = true,
    find = { expression -> listOfNotNull(elvisMutant(expression)) },
)

private fun MutationContext.elvisMutant(expression: IrExpression): Mutant? {
    val elvis = blockOfNullCheck(expression, IrStatementOrigin.ELVIS) ?: return null
    val left = (elvis.statements.first() as IrVariable).initializer ?: return null
    val range = rangeOf(elvis) ?: return null
    val right = textAfterToken(range.copy(start = left.endOffset), "?:") ?: return null
    return Mutant("LogicalOperator", range, right) { current -> treatAsNull(current) }
}
