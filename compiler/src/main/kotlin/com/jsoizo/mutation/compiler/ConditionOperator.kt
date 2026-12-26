package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irFalse
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irTrue
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

internal val conditionOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression ->
        listOfNotNull(conditionMutant(expression, fixed = false), conditionMutant(expression, fixed = true))
    },
)

private fun MutationContext.conditionMutant(condition: IrExpression, fixed: Boolean): Mutant? {
    val branch = parentOf(condition) as? IrBranch ?: return null
    if (branch is IrElseBranch || branch.condition !== condition) return null
    val conditional = parentOf(branch) as? IrWhen ?: return null
    val canBeFixed = when (conditional.origin) {
        IrStatementOrigin.IF -> !fixed || branch !== conditional.branches.last()
        IrStatementOrigin.WHEN -> !fixed && !throwsWithoutMatch(conditional)
        else -> false
    }
    val isUnchanged = (condition as? IrConst)?.value == fixed
    if (!canBeFixed || isUnchanged || breaksSmartCast(condition, fixed)) return null

    val range = conditionRange(condition) ?: return null
    return Mutant(MutatorName.ConditionalExpression, range, fixed.toString()) { current ->
        if (fixed) or(current, select()) else and(current, not(select()))
    }
}

/** An exhaustive `when` without `else` ends in a generated call that throws. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun MutationContext.throwsWithoutMatch(conditional: IrWhen): Boolean {
    val lastCall = conditional.branches.last().result as? IrCall ?: return false
    return lastCall.symbol == builtIns.noWhenBranchMatchedExceptionSymbol ||
        lastCall.symbol.owner.fqNameWhenAvailable?.asString() == "kotlin.internal.throwNoWhenBranchMatchedException"
}

internal fun MutationBuilder.and(left: IrExpression, right: IrExpression): IrExpression =
    ir.irIfThenElse(ir.context.irBuiltIns.booleanType, left, right, ir.irFalse())

internal fun MutationBuilder.or(left: IrExpression, right: IrExpression): IrExpression =
    ir.irIfThenElse(ir.context.irBuiltIns.booleanType, left, ir.irTrue(), right)

internal fun MutationBuilder.not(operand: IrExpression): IrExpression =
    ir.irCall(ir.context.irBuiltIns.booleanNotSymbol).apply { arguments[0] = operand }
