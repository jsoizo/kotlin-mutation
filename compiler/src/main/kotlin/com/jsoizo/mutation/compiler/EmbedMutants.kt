package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid

internal class IdentifiedMutant(val id: Int, val mutant: Mutant)

internal fun embedMutants(
    file: IrFile,
    mutantsByTarget: Map<IrExpression, List<IdentifiedMutant>>,
    select: IrSimpleFunctionSymbol,
    pluginContext: IrPluginContext,
) {
    file.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitExpression(expression: IrExpression): IrExpression {
            expression.transformChildrenVoid()
            val mutants = mutantsByTarget[expression] ?: return expression
            val owner = checkNotNull(currentScope).scope.scopeOwnerSymbol
            val builder = DeclarationIrBuilder(pluginContext, owner, expression.startOffset, expression.endOffset)
            return builder.irBlock(resultType = expression.type) {
                +mutants.fold(expression) { current, identified ->
                    val mutationBuilder = MutationBuilder(this, select, identified.id)
                    identified.mutant.embed(mutationBuilder, current)
                }
            }
        }
    })
}
