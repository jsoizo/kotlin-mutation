package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBuilder
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTry
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.defaultValueForType
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

internal val callRemovalOperator = MutationOperator(
    id = "call-removal",
    enabledByDefault = true,
    find = { expression -> listOfNotNull(callRemovalMutant(expression)) },
)

private fun MutationContext.callRemovalMutant(expression: IrExpression): Mutant? {
    if (parentOf(expression)?.coercedToUnit() != null) return null
    val call = (expression.coercedToUnit() ?: expression) as? IrCall ?: return null
    if (call.origin != null && call.origin != IrStatementOrigin.INVOKE) return null
    if (call.type.isNothing() || !isValueUnused(expression) || call.initializesOuterVariable()) return null
    if (expression.type.isValueClass() || isEndOfFunctionWithResult(expression)) return null
    val range = rangeOf(call) ?: return null

    return Mutant("CallRemoval", range, "Unit") { current ->
        ir.irIfThenElse(expression.type, select(), ir.unusedValue(expression.type), current)
    }
}

internal fun IrElement.coercedToUnit(): IrExpression? =
    (this as? IrTypeOperatorCall)?.takeIf { it.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT }?.argument

private fun MutationContext.isValueUnused(element: IrElement): Boolean = when (val parent = parentOf(element)) {
    is IrBlockBody -> true
    is IrTypeOperatorCall -> parent.coercedToUnit() != null
    is IrContainerExpression -> parent.statements.last() !== element || isValueUnused(parent)
    is IrLoop -> parent.body === element
    is IrTry -> parent.finallyExpression === element || isValueUnused(parent)
    is IrCatch -> isValueUnused(parent)
    is IrBranch -> parent.result === element && isValueUnused(parent)
    // Other origins are parts of `?.`, `?:`, `&&`, and `||`
    is IrWhen -> parent.origin in setOf(IrStatementOrigin.IF, IrStatementOrigin.WHEN) && isValueUnused(parent)
    else -> false
}

/** Without `run { while (true) { … } }` at its end, a function would return no value, which is undefined behavior on Native. */
private fun MutationContext.isEndOfFunctionWithResult(element: IrElement): Boolean = when (val parent = parentOf(element)) {
    is IrBlockBody ->
        parent.statements.last() === element && (parentOf(parent) as? IrSimpleFunction)?.returnType?.isUnit() == false
    is IrContainerExpression -> parent.statements.last() === element && isEndOfFunctionWithResult(parent)
    is IrTry -> parent.finallyExpression !== element && isEndOfFunctionWithResult(parent)
    is IrTypeOperatorCall, is IrCatch, is IrBranch, is IrWhen -> isEndOfFunctionWithResult(parent)
    else -> false
}

/** Without `run { y = 1 }`, a later read of `val y: Int` would read a variable that has no value. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.initializesOuterVariable(): Boolean {
    val declared = mutableSetOf<IrVariable>()
    val initialized = mutableSetOf<IrVariable>()
    acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

        override fun visitVariable(declaration: IrVariable) {
            declared += declaration
            super.visitVariable(declaration)
        }

        override fun visitSetValue(expression: IrSetValue) {
            val variable = expression.symbol.owner as? IrVariable
            if (variable != null && variable.initializer == null && !variable.isLateinit) initialized += variable
            super.visitSetValue(expression)
        }
    })
    return (initialized - declared).isNotEmpty()
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrType.isValueClass(): Boolean = classOrNull?.owner?.isValue == true

/** The branches of `if (c) set.add(1) else set.remove(1)` have the type of the calls even where the result is unused. */
private fun IrBuilder.unusedValue(type: IrType): IrExpression =
    if (type.isUnit()) irUnit() else IrConstImpl.defaultValueForType(startOffset, endOffset, type)
