package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen

internal val logicalOperandOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> (expression as? IrWhen)?.let(::logicalOperandMutants).orEmpty() },
)

private fun MutationContext.logicalOperandMutants(expression: IrWhen): List<Mutant> {
    val token = logicalTokenOffset(expression) ?: return emptyList()
    val range = rangeOf(expression) ?: return emptyList()
    val left = rangeOf(expression.leftOperand) ?: return emptyList()
    val right = rangeOf(expression.rightOperand) ?: return emptyList()

    fun operandText(operand: SourceRange, searchedForParenthesis: SourceRange) =
        if (findToken(searchedForParenthesis, "(") == null) textOf(operand) else "(${textOf(operand)})"

    val keepLeft = Mutant(MutatorName.LogicalOperator, range, operandText(left, SourceRange(range.start, left.start))) { current ->
        val operand = expression.rightOperand
        expression.rightOperand = if (expression.isAnd) or(select(), operand) else and(not(select()), operand)
        current
    }
    val keepRight = Mutant(MutatorName.LogicalOperator, range, operandText(right, SourceRange(token, right.start))) { current ->
        val operand = expression.leftOperand
        expression.leftOperand = if (expression.isAnd) or(operand, select()) else and(operand, not(select()))
        current
    }
    // Dropping an operand of `&&` fixes it to `true`, and dropping one of `||` fixes it to `false`
    return listOfNotNull(
        keepLeft.takeUnless { breaksSmartCast(expression.rightOperand, outcome = expression.isAnd) },
        keepRight.takeUnless { breaksSmartCast(expression.leftOperand, outcome = expression.isAnd) },
    ).distinctBy { it.replacement }
}

internal val IrWhen.isLogical get() = origin == IrStatementOrigin.ANDAND || origin == IrStatementOrigin.OROR
internal val IrWhen.isAnd get() = origin == IrStatementOrigin.ANDAND

internal var IrWhen.leftOperand: IrExpression
    get() = branches[0].condition
    private set(value) { branches[0].condition = value }

/** `a && b` compiles to `if (a) b else false`, and `a || b` to `if (a) true else b`. */
internal var IrWhen.rightOperand: IrExpression
    get() = branches[if (isAnd) 0 else 1].result
    private set(value) { branches[if (isAnd) 0 else 1].result = value }

/** Returns null for the `||` of `1, 2 ->` and the `&&` of a guard, which are not in the source. */
private fun MutationContext.logicalTokenOffset(expression: IrWhen): Int? {
    if (!expression.isLogical) return null
    val left = conditionRange(expression.leftOperand) ?: return null
    val right = conditionRange(expression.rightOperand) ?: return null
    return findLogicalToken(expression, left, right)
}

private fun MutationContext.findLogicalToken(expression: IrWhen, left: SourceRange, right: SourceRange): Int? =
    findToken(SourceRange(left.end, right.start), if (expression.isAnd) "&&" else "||")?.start

/** The IR range of `1, 2` covers only `1`, so this joins the ranges of the operands. */
internal fun MutationContext.conditionRange(condition: IrExpression): SourceRange? {
    if (condition !is IrWhen || !condition.isLogical) return rangeOf(condition)
    val left = conditionRange(condition.leftOperand) ?: return null
    val right = conditionRange(condition.rightOperand) ?: return null
    val isWritten = findLogicalToken(condition, left, right) != null
    return if (isWritten) rangeOf(condition) else SourceRange(left.start, right.end)
}
