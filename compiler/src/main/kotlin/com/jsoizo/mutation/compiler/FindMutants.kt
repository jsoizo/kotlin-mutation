package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

internal class FoundMutant(val target: IrExpression, val operator: MutationOperator, val mutant: Mutant)

internal fun MutationContext.findMutants(file: IrFile, operators: List<MutationOperator>): List<FoundMutant> =
    file.mutableExpressions()
        .flatMap { target ->
            operators.flatMap { operator -> operator.find(this, target).map { FoundMutant(target, operator, it) } }
        }
        .sortedWith(
            compareBy({ it.mutant.range.start }, { it.mutant.range.end }, { operators.indexOf(it.operator) }),
        )

private fun IrFile.mutableExpressions(): List<IrExpression> = buildList {
    acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            element.acceptChildrenVoid(this)
        }

        override fun visitExpression(expression: IrExpression) {
            add(expression)
            super.visitExpression(expression)
        }

        override fun visitProperty(declaration: IrProperty) {
            if (!declaration.isConst) super.visitProperty(declaration)
        }

        override fun visitValueParameter(declaration: IrValueParameter) {
            if (!declaration.hasExpectDefault()) declaration.defaultValue?.acceptVoid(this)
        }
    })
}

/** The compiler copies the default arguments of an `expect` function to its `actual` function, where the source has none. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrValueParameter.hasExpectDefault(): Boolean {
    val function = parent as? IrFunction ?: return false
    if (function.isExpect) return true

    val sourceFunction = (function.metadata as? FirMetadataSource.Function)?.fir
    val sourceParameter = sourceFunction?.valueParameters?.firstOrNull { it.name == name }
    return sourceParameter != null && sourceParameter.defaultValue == null
}
