package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.IrBuilder
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrBreakContinue
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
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
import org.jetbrains.kotlin.ir.util.allOverridden
import org.jetbrains.kotlin.ir.util.defaultValueForType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isBoxedArray
import org.jetbrains.kotlin.ir.util.isPrimitiveArray
import org.jetbrains.kotlin.ir.util.isUnsignedArray
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

/** The function that each notation calls. The `set` in `list[0] += 1` has the origin of `+=`, so it does not match. */
private val assignmentFunctions = mapOf(
    IrStatementOrigin.EQ to "set",
    IrStatementOrigin.PLUSEQ to "plusAssign",
    IrStatementOrigin.MINUSEQ to "minusAssign",
    IrStatementOrigin.MULTEQ to "timesAssign",
    IrStatementOrigin.DIVEQ to "divAssign",
    IrStatementOrigin.PERCEQ to "remAssign",
)

internal val callRemovalOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> listOfNotNull(callRemovalMutant(expression)) },
)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.callRemovalMutant(expression: IrExpression): Mutant? {
    if (parentOf(expression)?.coercedToUnit() != null) return null
    val call = (expression.coercedToUnit() ?: expression) as? IrCall ?: return null
    if (!call.isWrittenCall() || call.symbol.owner.isArrayMember()) return null
    if (call.type.isNothing() || !isValueUnused(expression) || call.initializesOuterVariable()) return null
    if (expression.type.isValueClass() || canLeaveFunctionWithoutResult(call) || isExcluded(call.symbol.owner)) return null
    val range = rangeOf(call) ?: return null

    return Mutant(MutatorName.CallRemoval, range, "Unit") { current ->
        ir.irIfThenElse(expression.type, select(), ir.unusedValue(expression.type), current)
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.isWrittenCall(): Boolean = when (origin) {
    null, IrStatementOrigin.INVOKE -> true
    else -> symbol.owner.name.asString() == assignmentFunctions[origin]
}

private fun MutationContext.isExcluded(function: IrSimpleFunction): Boolean {
    val names = function.allOverridden(includeSelf = true).mapNotNull { it.fqNameWhenAvailable?.asString() }
    return excludedCalls.any { pattern -> names.any(pattern::matches) }
}

/** Without `array[i++] = x`, a loop that needs `i++` could run forever. */
private fun IrFunction.isArrayMember(): Boolean =
    dispatchReceiverParameter?.type?.run { isBoxedArray || isPrimitiveArray() || isUnsignedArray() } == true

internal fun IrElement.coercedToUnit(): IrExpression? =
    (this as? IrTypeOperatorCall)?.takeIf { it.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT }?.argument

internal fun MutationContext.isValueUnused(element: IrElement): Boolean = when (val parent = parentOf(element)) {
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
        if (parent is IrContainerExpression && leaveFunction(parent.statements.after(child))) return false
        if (parent is IrBlockBody) {
            val function = parentOf(parent) as? IrSimpleFunction
            if (function != null && !function.returnType.isUnit()) return parent.statements.after(child).none { it.neverCompletes() }
        }
        if (parent is IrLoop && parent.neverCompletes()) return false
        child = parent
    }
    return false
}

private fun List<IrStatement>.after(child: IrElement): List<IrStatement> = dropWhile { it !== child }.drop(1)

/**
 * Whether [statements] always end the function with a value.
 * After a jump to a loop or a lambda around them, the function can still end without one. The compiler also accepts a read of
 * a variable without a value here, if the removed call never completes.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.leaveFunction(statements: List<IrStatement>): Boolean {
    if (statements.none { it.neverCompletes() }) return false
    val elements = statements.flatMap { it.descendants() }.toSet()
    return elements.none { element ->
        when (element) {
            is IrBreakContinue -> element.loop !in elements
            is IrReturn -> element.returnTargetSymbol.owner.let { it !in elements && parentOf(it) is IrFunctionExpression }
            is IrGetValue -> (element.symbol.owner as? IrVariable)
                ?.let { it !in elements && it.initializer == null && !it.isLateinit } == true
            else -> false
        }
    }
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
            if (expression.type.isNothing() || expression is IrLoop && expression.isEndless()) {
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
