package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrThrow
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.types.isPrimitiveType
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/**
 * Whether fixing [condition] to [outcome] runs code with a smart cast that holds only when [condition] really has that
 * outcome. Such a mutant would only fail with a `NullPointerException` or `ClassCastException`.
 */
internal fun MutationContext.breaksSmartCast(condition: IrExpression, outcome: Boolean): Boolean =
    (narrowings(condition, outcome) + possibleNarrowings(condition, outcome)).any { runsCast(it, condition, outcome) }

/** [value] is the symbols of a stable value such as `q.v`. [type] is null if the check only rules out `null`. */
private data class Narrowing(val value: List<IrSymbol>, val type: IrType?) {
    fun implies(other: Narrowing) = value == other.value && (other.type == null || other.type == type)
}

private fun MutationContext.narrowings(condition: IrExpression, outcome: Boolean): List<Narrowing> = when (condition) {
    is IrCall -> when {
        condition.symbol == builtIns.booleanNotSymbol -> narrowings(checkNotNull(condition.arguments[0]), !outcome)
        condition.isEquality() -> {
            val (left, right) = condition.arguments.map(::checkNotNull)
            listOf(left to right, right to left).filter { (_, other) -> other.isKnownNotNull(outcome) }
                .flatMap { (operand, _) -> operand.narrowingsIfNotNull() }
        }
        else -> emptyList()
    }
    is IrTypeOperatorCall -> when (condition.operator) {
        IrTypeOperator.INSTANCEOF -> if (outcome) condition.typeNarrowings() else emptyList()
        IrTypeOperator.NOT_INSTANCEOF -> if (outcome) emptyList() else condition.typeNarrowings()
        else -> emptyList()
    }
    is IrWhen -> if (condition.isLogical) {
        combine(condition, outcome, narrowings(condition.leftOperand, outcome), narrowings(condition.rightOperand, outcome))
    } else {
        emptyList()
    }
    else -> emptyList()
}

/** Smart casts that depend on something else than [condition] itself: a contract, or the check stored in a `val`. */
private fun MutationContext.possibleNarrowings(condition: IrExpression, outcome: Boolean): List<Narrowing> = when {
    condition is IrGetValue -> condition.immutableInitializer()
        ?.let { narrowings(it, outcome) + possibleNarrowings(it, outcome) }.orEmpty()
    condition is IrCall && condition.symbol == builtIns.booleanNotSymbol ->
        possibleNarrowings(checkNotNull(condition.arguments[0]), !outcome)
    condition is IrCall && !condition.isEquality() ->
        condition.arguments.filterNotNull().filter { it.type.isNullable() }
            .mapNotNull { argument -> argument.stableValue()?.let { Narrowing(it, type = null) } }
    condition is IrWhen && condition.isLogical ->
        possibleNarrowings(condition.leftOperand, outcome) + possibleNarrowings(condition.rightOperand, outcome)
    else -> emptyList()
}

private fun combine(logical: IrWhen, outcome: Boolean, left: List<Narrowing>, right: List<Narrowing>): List<Narrowing> =
    if (logical.isAnd == outcome) {
        left + right
    } else {
        left.filter { narrowing -> right.any { it.value == narrowing.value } }
            .map { narrowing -> if (right.any { it.implies(narrowing) }) narrowing else narrowing.copy(type = null) }
    }

private fun IrCall.isEquality() =
    arguments.size == 2 && origin in setOf(
        IrStatementOrigin.EQEQ, IrStatementOrigin.EQEQEQ, IrStatementOrigin.EXCLEQ, IrStatementOrigin.EXCLEQEQ,
    )

/** Whether comparing with this expression shows that the other side is not null when the comparison is [equal]. */
private fun IrExpression.isKnownNotNull(equal: Boolean) =
    if (equal) !type.isNullable() else this is IrConst && value == null

private fun IrTypeOperatorCall.typeNarrowings(): List<Narrowing> =
    listOfNotNull(argument.stableValue()?.let { Narrowing(it, typeOperand) }) + argument.narrowingsIfNotNull()

/** `x?.length != null` and `(x as? T) != null` also narrow `x`. */
private fun IrExpression.narrowingsIfNotNull(): List<Narrowing> {
    val narrowedInside = when (this) {
        is IrTypeOperatorCall -> when {
            operator == IrTypeOperator.SAFE_CAST -> typeNarrowings()
            isImplicit() -> argument.narrowingsIfNotNull()
            else -> emptyList()
        }
        is IrGetValue -> immutableInitializer()?.narrowingsIfNotNull().orEmpty()
        is IrBlock -> if (origin == IrStatementOrigin.SAFE_CALL) {
            val receiver = (statements.first() as IrVariable).initializer
            val selector = (statements.last() as IrWhen).branches.last().result
            receiver?.narrowingsIfNotNull().orEmpty() + selector.narrowingsIfNotNull()
        } else {
            emptyList()
        }
        else -> emptyList()
    }
    return narrowedInside + listOfNotNull(stableValue()?.let { Narrowing(it, type = null) })
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrGetValue.immutableInitializer(): IrExpression? =
    (symbol.owner as? IrVariable)?.takeUnless { it.isVar }?.initializer

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrExpression.stableValue(): List<IrSymbol>? = when (this) {
    is IrGetValue -> immutableInitializer()?.stableValue() ?: listOf(symbol)
    is IrGetObjectValue -> listOf(symbol)
    is IrTypeOperatorCall -> if (isImplicit()) argument.stableValue() else null
    is IrCall -> symbol.owner.correspondingPropertySymbol?.takeIf { origin == IrStatementOrigin.GET_PROPERTY }?.let { property ->
        if (arguments.isEmpty()) listOf(property) else arguments.singleOrNull()?.stableValue()?.plus(property)
    }
    else -> null
}

private fun IrTypeOperatorCall.isImplicit() = operator.name.startsWith("IMPLICIT_")

/** Whether code that runs because [expression] has [outcome] contains a cast that needs [narrowing]. */
private fun MutationContext.runsCast(narrowing: Narrowing, expression: IrExpression, outcome: Boolean): Boolean {
    val parent = parentOf(expression)
    if (parent is IrCall && parent.symbol == builtIns.booleanNotSymbol) return runsCast(narrowing, parent, !outcome)
    if (parent is IrLoop && parent.condition === expression && outcome) return hasCast(narrowing, parent.body)

    val conditional = (parent as? IrBranch)?.let(::parentOf) as? IrWhen
    return when {
        parent !is IrBranch || conditional == null -> runsCastAfter(narrowing, expression)
        conditional.isLogical -> {
            val evaluatesRight = conditional.leftOperand === expression && outcome == conditional.isAnd
            val right = conditional.rightOperand
            val narrowedAgain = evaluatesRight && narrowings(right, outcome).any { it.implies(narrowing) }
            (evaluatesRight && hasCast(narrowing, right)) || (!narrowedAgain && runsCast(narrowing, conditional, outcome))
        }
        parent.condition !== expression -> runsCastAfter(narrowing, expression)
        else -> {
            val later = conditional.branches.drop(conditional.branches.indexOf(parent) + 1)
            val runsInBranch = if (outcome) hasCast(narrowing, parent.result) else hasCast(narrowing, later)
            // The code after the branches relied on the skipped side to leave, or to assign another value
            val skipped = if (outcome) later.map { it.result } else listOf(parent.result)
            runsInBranch || (skipped.any { it.leaves() || it.assigns(narrowing.value.first()) } && runsCastAfter(narrowing, conditional))
        }
    }
}

private fun MutationContext.runsCastAfter(narrowing: Narrowing, element: IrElement): Boolean {
    val parent = parentOf(element) ?: return false
    if (parent is IrFunction || parent is IrClass || parent is IrReturn || parent is IrThrow) return false
    val runs = when (parent) {
        is IrBranch -> parent.condition === element && (hasCast(narrowing, parent.result) || hasCast(narrowing, laterBranches(parent)))
        is IrWhen -> false
        is IrLoop -> parent.condition === element && hasCast(narrowing, parent.body)
        else -> parent.children().dropWhile { it !== element }.drop(1).any { hasCast(narrowing, it) }
    }
    return runs || runsCastAfter(narrowing, parent)
}

private fun MutationContext.laterBranches(branch: IrBranch): List<IrBranch> =
    (parentOf(branch) as? IrWhen)?.branches.orEmpty().dropWhile { it !== branch }.drop(1)

private fun IrElement.children(): List<IrElement> = buildList {
    acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) { add(element) }
    })
}

private fun IrElement.leaves(): Boolean = when (this) {
    is IrContainerExpression -> statements.any { it.leaves() }
    is IrTypeOperatorCall -> argument.leaves()
    is IrVariable -> initializer?.leaves() == true
    is IrWhen -> branches.last() is IrElseBranch && branches.all { it.result.leaves() }
    is IrExpression -> type.isNothing()
    else -> false
}

private fun IrElement.assigns(variable: IrSymbol): Boolean =
    (this is IrSetValue && symbol == variable) || children().any { it.assigns(variable) }

private fun MutationContext.hasCast(narrowing: Narrowing, branches: List<IrBranch>): Boolean {
    val branch = branches.firstOrNull() ?: return false
    fun narrowsAgain(outcome: Boolean) = narrowings(branch.condition, outcome).any { it.implies(narrowing) }
    return hasCast(narrowing, branch.condition) ||
        (!narrowsAgain(true) && hasCast(narrowing, branch.result)) ||
        (!narrowsAgain(false) && hasCast(narrowing, branches.drop(1)))
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.hasCast(narrowing: Narrowing, element: IrElement?): Boolean {
    var found = false
    element?.acceptVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            if (!found) element.acceptChildrenVoid(this)
        }

        override fun visitWhen(expression: IrWhen) {
            found = found || hasCast(narrowing, expression.branches)
        }

        override fun visitTypeOperator(expression: IrTypeOperatorCall) {
            // `null is T` is false, so the implicit cast to `Any` in a later type check cannot fail
            val isSafeCheck = narrowing.type == null && expression.argument.isCast(narrowing) &&
                expression.operator in setOf(IrTypeOperator.INSTANCEOF, IrTypeOperator.NOT_INSTANCEOF)
            if (isSafeCheck) return
            found = found || expression.isCast(narrowing)
            super.visitTypeOperator(expression)
        }

        override fun visitCall(expression: IrCall) {
            // `x > 0` reads a smart-cast `x` of type `Int?` without an implicit cast
            found = found || expression.symbol.owner.parameters.zip(expression.arguments).any { (parameter, argument) ->
                argument != null && parameter.type.isPrimitiveType() && !argument.type.isPrimitiveType() &&
                    argument.stableValue() == narrowing.value
            }
            super.visitCall(expression)
        }
    })
    return found
}

private fun IrExpression.isCast(narrowing: Narrowing) =
    this is IrTypeOperatorCall && operator == IrTypeOperator.IMPLICIT_CAST && argument.stableValue() == narrowing.value
