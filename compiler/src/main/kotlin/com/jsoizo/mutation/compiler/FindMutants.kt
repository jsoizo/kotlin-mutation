package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrRichCallableReference
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

internal class FoundMutant(val target: IrExpression, val operator: MutationOperator, val mutant: Mutant)

internal class MutationCandidateExpressions(val expressions: List<IrExpression>, val parents: Map<IrElement, IrElement>)

internal fun MutationContext.findMutants(
    expressions: List<IrExpression>,
    operators: List<MutationOperator>,
): List<FoundMutant> =
    expressions
        .flatMap { target ->
            operators.flatMap { operator -> operator.find(this, target).map { FoundMutant(target, operator, it) } }
        }
        .sortedWith(
            compareBy({ it.mutant.range.start }, { it.mutant.range.end }, { operators.indexOf(it.operator) }),
        )

internal fun IrFile.mutationCandidateExpressions(): MutationCandidateExpressions {
    val expressions = mutableListOf<IrExpression>()
    val parents = mutableMapOf<IrElement, IrElement>()
    acceptChildrenVoid(object : IrVisitorVoid() {
        private var parent: IrElement = this@mutationCandidateExpressions

        override fun visitElement(element: IrElement) {
            val outer = parent
            parents[element] = outer
            parent = element
            element.acceptChildrenVoid(this)
            parent = outer
        }

        override fun visitExpression(expression: IrExpression) {
            expressions += expression
            super.visitExpression(expression)
        }

        override fun visitFunction(declaration: IrFunction) {
            if (declaration.isWritten() && parent !is IrRichCallableReference<*>) super.visitFunction(declaration)
        }

        override fun visitClass(declaration: IrClass) {
            if (declaration.isWritten()) super.visitClass(declaration)
        }

        override fun visitProperty(declaration: IrProperty) {
            if (!declaration.isConst) super.visitProperty(declaration)
        }

        override fun visitValueParameter(declaration: IrValueParameter) {
            if (!declaration.hasExpectDefault() && !declaration.isAnnotationParameter()) super.visitValueParameter(declaration)
        }
    })
    return MutationCandidateExpressions(expressions, parents)
}

/** Generated functions, such as the accessors of a delegated property, can have the source range of other code. */
private fun IrDeclaration.isWritten(): Boolean =
    // The type of the origin constants differs between patch releases of Kotlin, so their names are compared
    origin.name in setOf("DEFINED", "LOCAL_FUNCTION", "LOCAL_FUNCTION_FOR_LAMBDA")

/** The default value of an annotation parameter must stay a constant. */
private fun IrValueParameter.isAnnotationParameter(): Boolean =
    ((parent as? IrConstructor)?.parent as? IrClass)?.kind == ClassKind.ANNOTATION_CLASS

/** The compiler copies the default arguments of an `expect` function to its `actual` function, where the source has none. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrValueParameter.hasExpectDefault(): Boolean {
    val function = parent as? IrFunction ?: return false
    if (function.isExpect) return true

    val sourceFunction = (function.metadata as? FirMetadataSource.Function)?.fir
    val sourceParameter = sourceFunction?.valueParameters?.firstOrNull { it.name == name }
    return sourceParameter != null && sourceParameter.defaultValue == null
}
