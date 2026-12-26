package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.declarations.FirContractDescriptionOwner
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.lazy.AbstractFir2IrLazyDeclaration
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetField
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrMemberAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrStringConcatenation
import org.jetbrains.kotlin.ir.expressions.IrThrow
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.getClass
import org.jetbrains.kotlin.ir.types.isBoolean
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.isPrimitiveType
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.isSubtypeOf
import org.jetbrains.kotlin.ir.util.resolveFakeOverride
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid
import org.jetbrains.kotlin.name.StandardClassIds

/**
 * Whether fixing [condition] to [outcome] runs code with a smart cast that holds only when [condition] really has that
 * outcome. Such a mutant would only fail with a `NullPointerException` or `ClassCastException`.
 */
internal fun MutationContext.breaksSmartCast(condition: IrExpression, outcome: Boolean): Boolean =
    breaksAny(narrowings(condition, outcome) + possibleNarrowings(condition, outcome), condition, outcome)

/** Like [breaksSmartCast], but only for smart casts that come from a contract or from a check stored in a `val`. */
internal fun MutationContext.breaksPossibleSmartCast(condition: IrExpression, outcome: Boolean): Boolean =
    breaksAny(possibleNarrowings(condition, outcome), condition, outcome)

private fun MutationContext.breaksAny(narrowings: List<Narrowing>, condition: IrExpression, outcome: Boolean): Boolean =
    skipsRequiredCode && narrowings.any { runsCast(it, condition, outcome) }

/** [value] is the symbols of a stable value such as `q.v`. [type] is null if the check only rules out `null`. */
private data class Narrowing(val value: List<IrSymbol>, val type: IrType?) {
    val excludesNull get() = type?.isNullable() != true

    fun implies(other: Narrowing) = value == other.value && (other.type == type || other.type == null && excludesNull)
}

private fun MutationContext.narrowings(condition: IrExpression, outcome: Boolean): List<Narrowing> = when (condition) {
    is IrCall -> when {
        condition.symbol == builtIns.booleanNotSymbol -> narrowings(checkNotNull(condition.arguments[0]), !outcome)
        condition.isEquality() -> {
            val (left, right) = condition.arguments.map(::checkNotNull)
            val notNull = listOf(left to right, right to left).filter { (_, other) -> other.isKnownNotNull(outcome) }
                .flatMap { (operand, _) -> narrowingsIfNotNull(operand) }
            notNull + condition.comparedToBoolean().flatMap { (operand, value) -> narrowings(operand, outcome == value) }
        }
        else -> emptyList()
    }
    is IrTypeOperatorCall -> when (condition.operator) {
        IrTypeOperator.INSTANCEOF -> if (outcome) typeNarrowings(condition) else emptyList()
        IrTypeOperator.NOT_INSTANCEOF -> if (outcome) emptyList() else typeNarrowings(condition)
        else -> emptyList()
    }
    is IrWhen -> if (condition.isLogical) {
        combine(condition, outcome, narrowings(condition.leftOperand, outcome), narrowings(condition.rightOperand, outcome))
    } else {
        emptyList()
    }
    // `a ?: false` is true only if `a` is not null
    is IrBlock -> if (condition.origin == IrStatementOrigin.ELVIS) {
        val fallback = (condition.statements.last() as IrWhen).branches.first().result as? IrConst
        val left = (condition.statements.first() as IrVariable).initializer
        if (fallback != null && fallback.value != outcome) left?.let(::narrowingsIfNotNull).orEmpty() else emptyList()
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
    condition is IrCall && condition.isEquality() ->
        condition.comparedToBoolean().flatMap { (operand, value) -> possibleNarrowings(operand, outcome == value) }
    condition is IrCall -> contractNarrowings(condition)
    condition is IrBlock && condition.origin == IrStatementOrigin.SAFE_CALL ->
        possibleNarrowings(condition.safeCallSelector, outcome)
    condition is IrWhen && condition.isLogical ->
        possibleNarrowings(condition.leftOperand, outcome) + possibleNarrowings(condition.rightOperand, outcome)
    else -> emptyList()
}

private fun MutationContext.contractNarrowings(call: IrCall): List<Narrowing> {
    if (!call.canHaveContract()) return emptyList()
    // An argument that is already cast was narrowed by an earlier check
    val arguments = (call.arguments.filterNotNull() - call.unboxedArguments().toSet())
        .filterNot { it is IrTypeOperatorCall && it.isImplicit() && !it.type.isNullable() }
    val checked = arguments.mapNotNull { argument -> argument.stableValue()?.let { Narrowing(it, type = null) } }
    // The contract can be about a condition, as in `returns(true) implies condition`
    val conditions = arguments.filter { it.type.isBoolean() }
        .flatMap { argument -> listOf(true, false).flatMap { narrowings(argument, it) + possibleNarrowings(argument, it) } }
    return checked + conditions
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrCall.canHaveContract(): Boolean {
    // The declaration that a library class inherits has no contract of its own
    val function = symbol.owner.let { it.resolveFakeOverride() ?: it }
    val declaration = (function as? AbstractFir2IrLazyDeclaration<*>)?.fir ?: (function.metadata as? FirMetadataSource.Function)?.fir
    // The compiler has no declaration for built-in checks such as `a == null` and `a!!`
    return when (declaration) {
        is FirProperty -> false
        is FirContractDescriptionOwner -> declaration.contractDescription != null
        else -> true
    }
}

/** `x > 0` reads a smart-cast `x` of type `Int?` without an implicit cast. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.unboxedArguments(): List<IrExpression> =
    symbol.owner.parameters.zip(arguments).mapNotNull { (parameter, argument) ->
        argument?.takeIf { parameter.type.isPrimitiveType() && !it.type.isPrimitiveType() }
    }

private fun combine(logical: IrWhen, outcome: Boolean, left: List<Narrowing>, right: List<Narrowing>): List<Narrowing> =
    if (logical.isAnd == outcome) {
        left + right
    } else {
        left.mapNotNull { narrowing ->
            when {
                right.any { it.implies(narrowing) } -> narrowing
                narrowing.excludesNull && right.any { it.value == narrowing.value && it.excludesNull } -> narrowing.copy(type = null)
                else -> null
            }
        }
    }

private fun IrCall.isEquality() =
    arguments.size == 2 && origin in setOf(
        IrStatementOrigin.EQEQ, IrStatementOrigin.EQEQEQ, IrStatementOrigin.EXCLEQ, IrStatementOrigin.EXCLEQEQ,
    )

/** Returns the operand and the literal of `check() == true` or `check() == false`. */
private fun IrCall.comparedToBoolean(): List<Pair<IrExpression, Boolean>> {
    val (left, right) = arguments.map(::checkNotNull)
    return listOf(left to right, right to left)
        .mapNotNull { (operand, other) -> ((other as? IrConst)?.value as? Boolean)?.let { operand to it } }
}

/** Whether comparing with this expression shows that the other side is not null when the comparison is [equal]. */
private fun IrExpression.isKnownNotNull(equal: Boolean) =
    if (equal) !type.isNullable() else this is IrConst && value == null

private fun MutationContext.typeNarrowings(
    check: IrTypeOperatorCall,
    nonNull: Boolean = !check.typeOperand.isNullable(),
): List<Narrowing> {
    val typeCheck = check.argument.stableValue()?.let { Narrowing(it, check.typeOperand) }
    return listOfNotNull(typeCheck) + if (nonNull) narrowingsIfNotNull(check.argument) else emptyList()
}

/** `x?.length != null` and `(x as? T) != null` also narrow `x`. */
private fun MutationContext.narrowingsIfNotNull(expression: IrExpression): List<Narrowing> {
    val narrowedInside = when (expression) {
        is IrTypeOperatorCall -> when {
            expression.operator == IrTypeOperator.SAFE_CAST -> typeNarrowings(expression, nonNull = true)
            expression.isImplicit() -> narrowingsIfNotNull(expression.argument)
            else -> emptyList()
        }
        is IrGetValue -> expression.immutableInitializer()?.let(::narrowingsIfNotNull).orEmpty()
        is IrBlock -> if (expression.origin == IrStatementOrigin.SAFE_CALL) {
            val receiver = (expression.statements.first() as IrVariable).initializer
            receiver?.let(::narrowingsIfNotNull).orEmpty() + narrowingsIfNotNull(expression.safeCallSelector)
        } else {
            emptyList()
        }
        // The result of `x!!` is never null, so comparing it says nothing new about `x`
        is IrCall -> if (expression.type.isNullable()) contractNarrowings(expression) else emptyList()
        else -> emptyList()
    }
    return narrowedInside + listOfNotNull(expression.stableValue()?.let { Narrowing(it, type = null) })
}

private val IrBlock.safeCallSelector get() = (statements.last() as IrWhen).branches.last().result

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrGetValue.immutableInitializer(): IrExpression? =
    (symbol.owner as? IrVariable)?.takeUnless { it.isVar }?.initializer

/** Identifies the value that this expression reads. After `val y = x`, [followsVariables] treats `y` as `x` even if `x` can change. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrExpression.stableValue(followsVariables: Boolean = false): List<IrSymbol>? = when (this) {
    is IrGetValue -> immutableInitializer()?.takeUnless { !followsVariables && isCopyOfVariable(it) }?.stableValue(followsVariables)
        ?: listOf(symbol)
    is IrGetField -> receiver?.stableValue(followsVariables).orEmpty() + symbol
    is IrGetObjectValue -> listOf(symbol)
    is IrTypeOperatorCall -> if (isImplicit()) argument.stableValue(followsVariables) else null
    is IrCall -> symbol.owner.correspondingPropertySymbol?.takeIf { origin == IrStatementOrigin.GET_PROPERTY }?.let { property ->
        if (arguments.isEmpty()) listOf(property) else arguments.singleOrNull()?.stableValue(followsVariables)?.plus(property)
    }
    else -> null
}

/** After `val y = x`, a `var x` can change, but the subject of `when (x)` stands for `x` itself. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrGetValue.isCopyOfVariable(initializer: IrExpression): Boolean =
    symbol.owner.origin.name != "IR_TEMPORARY_VARIABLE" && ((initializer as? IrGetValue)?.symbol?.owner as? IrVariable)?.isVar == true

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
            val run = if (outcome) listOf(parent.result) else later.map { it.result }
            val changesWhatFollows =
                skipped.any { it.neverCompletes() || it.assigns(narrowing.value.first()) } || run.any { it.leavesLoop() }
            runsInBranch || (changesWhatFollows && runsCastAfter(narrowing, conditional))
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

private fun IrElement.leavesLoop(): Boolean = this is IrBreak || children().any { it.leavesLoop() }

private fun IrElement.assigns(variable: IrSymbol): Boolean =
    (this is IrSetValue && symbol == variable) || children().any { it.assigns(variable) }

private fun MutationContext.hasCast(narrowing: Narrowing, branches: List<IrBranch>): Boolean {
    val branch = branches.firstOrNull() ?: return false
    fun narrowsAgain(outcome: Boolean) = narrowings(branch.condition, outcome).any { it.implies(narrowing) }
    return hasCast(narrowing, branch.condition) ||
        (!narrowsAgain(true) && hasCast(narrowing, branch.result)) ||
        (!narrowsAgain(false) && hasCast(narrowing, branches.drop(1)))
}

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
            val isSafeCheck = narrowing.type == null && isCast(expression.argument, narrowing) &&
                expression.operator in setOf(IrTypeOperator.INSTANCEOF, IrTypeOperator.NOT_INSTANCEOF)
            if (isSafeCheck) return
            found = found || isCast(expression, narrowing)
            super.visitTypeOperator(expression)
        }

        override fun visitCall(expression: IrCall) {
            found = found || expression.unboxedArguments().any { it.stableValue() == narrowing.value }
            super.visitCall(expression)
        }
    })
    return found
}

/** In `"<$x>"` or `f(x)` with a parameter of type `String?`, the implicit cast of a null `x` cannot fail. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.isPassedAsNullable(cast: IrTypeOperatorCall): Boolean {
    // Casts to these types unbox the value
    if (cast.typeOperand.isPrimitiveType() || cast.typeOperand.getClass()?.isValue == true) return false
    return when (val user = parentOf(cast)) {
        // Kotlin/Native 2.3 crashes if the first value is null
        is IrStringConcatenation -> user.arguments.first() !== cast
        is IrMemberAccessExpression<*> -> {
            val parameter = (user.symbol.owner as? IrFunction)?.parameters?.getOrNull(user.arguments.indexOf(cast))
            // Java code can reject `null` even if its parameter type allows it
            parameter?.type?.let { it.isMarkedNullable() && !it.hasAnnotation(StandardClassIds.Annotations.FlexibleNullability) } == true
        }
        is IrReturn -> (user.returnTargetSymbol.owner as? IrFunction)?.returnType?.isMarkedNullable() == true
        else -> false
    }
}

private fun MutationContext.isCast(expression: IrExpression, narrowing: Narrowing): Boolean {
    if (expression !is IrTypeOperatorCall || expression.operator != IrTypeOperator.IMPLICIT_CAST ||
        expression.argument.stableValue() != narrowing.value
    ) return false
    val onlyExcludesNull = expression.argument.type.makeNotNull()
        .isSubtypeOf(expression.typeOperand.makeNotNull(), typeSystem)
    if (!onlyExcludesNull) return true
    return narrowing.excludesNull && !(narrowing.type == null && isPassedAsNullable(expression))
}
