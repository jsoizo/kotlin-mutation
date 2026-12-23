package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBuilder
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTry
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.symbols.IrFunctionSymbol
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
    if (expression.type.isValueClass() || canLeaveFunctionWithoutResult(call)) return null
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

/** Removing an exit inside a call can let a non-Unit function fall through without a value on Native. */
private fun MutationContext.canLeaveFunctionWithoutResult(call: IrCall): Boolean {
    if (!call.containsExit()) return false

    var child: IrElement = call
    for (parent in generateSequence(parentOf(call), ::parentOf)) {
        if (parent is IrReturn || (parent is IrFunction && parentOf(parent) !is IrFunctionExpression)) return false
        if (parent is IrBlockBody) {
            val function = parentOf(parent) as? IrSimpleFunction
            if (function != null && !function.returnType.isUnit()) {
                return parent.statements.asSequence()
                    .dropWhile { it !== child }
                    .drop(1)
                    .none { it.neverCompletes() }
            }
        }
        if (parent is IrLoop && parent.neverCompletes()) return false
        child = parent
    }
    return false
}

private fun IrElement.neverCompletes(): Boolean = when (this) {
    is IrLoop -> (condition as? IrConst)?.value == true && !containsBreakOf(this)
    is IrContainerExpression -> statements.any { it.neverCompletes() }
    is IrTypeOperatorCall -> argument.neverCompletes()
    is IrWhen -> branches.last() is IrElseBranch && branches.all { it.result.neverCompletes() }
    is IrTry -> finallyExpression?.neverCompletes() == true ||
        tryResult.neverCompletes() && catches.all { it.result.neverCompletes() }
    is IrExpression -> type.isNothing()
    else -> false
}

private fun IrElement.containsBreakOf(loop: IrLoop): Boolean {
    var found = false
    acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            found = found || element is IrBreak && element.loop == loop
            if (!found) element.acceptChildrenVoid(this)
        }
    })
    return found
}

private fun IrCall.containsExit(): Boolean {
    var found = false
    val localFunctions = mutableSetOf<IrFunctionSymbol>()
    acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            if (!found) element.acceptChildrenVoid(this)
        }

        override fun visitFunction(declaration: IrFunction) {
            localFunctions += declaration.symbol
            super.visitFunction(declaration)
            localFunctions -= declaration.symbol
        }

        override fun visitReturn(expression: IrReturn) {
            if (expression.returnTargetSymbol !in localFunctions) found = true
            visitElement(expression)
        }

        override fun visitExpression(expression: IrExpression) {
            if (expression.type.isNothing() || expression is IrLoop && (expression.condition as? IrConst)?.value == true) {
                found = true
            }
            super.visitExpression(expression)
        }
    })
    return found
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
