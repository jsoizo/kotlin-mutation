package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall

internal val safeCastOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> listOfNotNull((expression as? IrTypeOperatorCall)?.let(::safeCastMutant)) },
)

private fun MutationContext.safeCastMutant(cast: IrTypeOperatorCall): Mutant? {
    if (cast.operator != IrTypeOperator.SAFE_CAST || isLeftOfNullCheck(cast)) return null
    val range = rangeOf(cast) ?: return null
    return Mutant(MutatorName.SafeCast, range, "null") { current ->
        val result = ir.irTemporary(current)
        ir.irIfThenElse(cast.type, select(), ir.irNull(), ir.irGet(result))
    }
}
