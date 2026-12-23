package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irTrue
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen

/**
 * `a ?: b` and `a?.b` compile to `{ val tmp = a; when { tmp == null -> b or null; else -> … } }`.
 * Returns this block, which has the [origin] of its operator, if [expression] is `tmp == null`.
 */
internal fun MutationContext.blockOfNullCheck(expression: IrExpression, origin: IrStatementOrigin): IrBlock? {
    val branch = parentOf(expression) as? IrBranch ?: return null
    val branches = parentOf(branch) as? IrWhen ?: return null
    val block = parentOf(branches) as? IrBlock ?: return null
    return block.takeIf { it.origin == origin && branches.branches.first() == branch && branch.condition == expression }
}

/** In `a?.b ?: c` and `a?.b?.c`, `null` instead of `a?.b` gives the same result as the mutant of the outer operator. */
internal fun MutationContext.isLeftOfNullCheck(expression: IrExpression): Boolean {
    val block = (parentOf(expression) as? IrVariable)?.let(::parentOf) as? IrBlock
    return block?.origin == IrStatementOrigin.ELVIS || block?.origin == IrStatementOrigin.SAFE_CALL
}

/** Calls `select` only if `a` is not null, because the mutant changes nothing otherwise. */
internal fun MutationBuilder.treatAsNull(nullCheck: IrExpression): IrExpression =
    ir.irIfThenElse(ir.context.irBuiltIns.booleanType, nullCheck, ir.irTrue(), select())
