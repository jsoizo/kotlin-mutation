package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.types.isNullableNothing
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

internal val elvisOperator = MutationOperator(
    id = "elvis",
    enabledByDefault = true,
    find = { expression -> listOfNotNull(elvisMutant(expression)) },
)

private fun MutationContext.elvisMutant(expression: IrExpression): Mutant? {
    val elvis = blockOfNullCheck(expression, IrStatementOrigin.ELVIS) ?: return null
    val left = (elvis.statements.first() as IrVariable).initializer ?: return null
    val fallback = (parentOf(expression) as IrBranch).result
    if (fallback.containsSmartCastToNull()) return null
    val range = rangeOf(elvis) ?: return null
    val right = textAfterToken(range.copy(start = left.endOffset), "?:") ?: return null
    return Mutant("LogicalOperator", range, right) { current -> treatAsNull(current) }
}

private fun IrExpression.containsSmartCastToNull(): Boolean {
    var found = false
    acceptVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            if (found) return
            found = element is IrTypeOperatorCall && element.operator == IrTypeOperator.IMPLICIT_CAST &&
                element.typeOperand.isNullableNothing()
            if (!found) element.acceptChildrenVoid(this)
        }
    })
    return found
}
