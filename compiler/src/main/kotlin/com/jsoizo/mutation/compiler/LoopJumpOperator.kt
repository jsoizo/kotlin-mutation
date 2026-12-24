package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.declarations.FirContractDescriptionOwner
import org.jetbrains.kotlin.fir.declarations.FirProperty
import org.jetbrains.kotlin.fir.lazy.AbstractFir2IrLazyDeclaration
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irBreak
import org.jetbrains.kotlin.ir.builders.irContinue
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrBreakContinue
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrContinue
import org.jetbrains.kotlin.ir.expressions.IrDeclarationReference
import org.jetbrains.kotlin.ir.expressions.IrDoWhileLoop
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrStringConcatenation
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.resolveFakeOverride

internal val loopJumpOperator = MutationOperator(
    id = "loop-jump",
    enabledByDefault = true,
    find = { expression ->
        listOfNotNull(
            when (expression) {
                is IrBreak -> breakMutant(expression)
                is IrContinue -> continueMutant(expression)
                else -> null
            },
        )
    },
)

private fun MutationContext.breakMutant(jump: IrBreak): Mutant? {
    val loop = jump.loop
    if (loop is IrDoWhileLoop && isRequiredBy(jump, loop.condition.descendants(), checkNotNull(loop.body))) return null
    return jumpMutant(jump, "break", "continue") { ir.irContinue(loop) }
}

private fun MutationContext.continueMutant(jump: IrContinue): Mutant? {
    val loop = jump.loop
    // The compiler requires no `return` after an endless loop, and ending without one is undefined behavior on Native
    if (loop.neverCompletes() && !canEndAfter(loop)) return null
    // The code after `while (a == null)` knows only from the condition that `a` is not null
    val skipped = if (loop.isEndless()) checkNotNull(loop.body) else loop.condition
    if (isRequiredBy(jump, codeAfter(loop), skipped)) return null
    return jumpMutant(jump, "continue", "break") { ir.irBreak(loop) }
}

private fun MutationContext.jumpMutant(
    jump: IrBreakContinue,
    keyword: String,
    changedKeyword: String,
    changedJump: MutationBuilder.() -> IrExpression,
): Mutant? {
    val range = rangeOf(jump) ?: return null
    val replacement = replaceToken(range, range, keyword, changedKeyword) ?: return null
    return Mutant("LoopJump", range, replacement) { current ->
        ir.irIfThenElse(ir.context.irBuiltIns.nothingType, select(), changedJump(), current)
    }
}

/** The loop in `run { while (true) { … } }` can also be the end of the function that calls `run`. */
private fun MutationContext.canEndAfter(element: IrElement): Boolean {
    val function = ancestorsOf(element).drop(1).firstOrNull { it is IrFunction } as? IrFunction ?: return true
    val needsResult = function !is IrConstructor && !function.returnType.isUnit()
    return !needsResult && (!isInlinedLambda(function) || canEndAfter(function))
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.isInlinedLambda(function: IrFunction): Boolean {
    val lambda = parentOf(function) as? IrFunctionExpression ?: return false
    return (parentOf(lambda) as? IrCall)?.symbol?.owner?.isInline == true
}

private fun MutationContext.codeAfter(loop: IrLoop): List<IrElement> =
    ancestorsOf(loop).takeWhile { it !is IrClass && it !is IrFile }.last()
        .descendants().filter { it.startOffset >= loop.endOffset }

private fun MutationContext.ancestorsOf(element: IrElement): Sequence<IrElement> = generateSequence(element, ::parentOf)

/** Whether [code] reads a variable that only [skipped] initializes, or has a smart cast that can come from [skipped]. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.isRequiredBy(jump: IrBreakContinue, code: List<IrElement>, skipped: IrElement): Boolean {
    val skippedElements = skipped.descendants()
    val declaredLater = skippedElements.filterIsInstance<IrVariable>().filter { it.startOffset > jump.startOffset }.map { it.symbol }
    val assigned = skippedElements.filterIsInstance<IrSetValue>().map { it.symbol }
        .filter { (it.owner as? IrVariable)?.initializer == null }
    val uninitialized = (declaredLater + assigned).toSet()
    val checked = checkedSymbols(skipped)
    fun IrExpression.isChecked() = descendants().originals().symbols().let { it.isNotEmpty() && checked.containsAll(it) }

    return code.any { element ->
        when (element) {
            is IrGetValue -> element.symbol in uninitialized
            is IrTypeOperatorCall -> element.operator == IrTypeOperator.IMPLICIT_CAST && element.argument.isChecked()
            // The operands of a primitive comparison have no IMPLICIT_CAST
            is IrCall -> element.arguments.withIndex().any { (index, argument) ->
                argument != null && argument.type.isMarkedNullable() &&
                    !element.symbol.owner.parameters[index].type.isMarkedNullable() && argument.isChecked()
            }
            else -> false
        }
    }
}

private fun List<IrElement>.symbols(): List<IrSymbol> = filterIsInstance<IrDeclarationReference>().map { it.symbol }

/** Returns the symbols that [code] can check, also through a `val` such as `val ok = a != null`. */
private fun MutationContext.checkedSymbols(code: IrElement): Set<IrSymbol> =
    generateSequence(setOf(code)) { level ->
        level.flatMap(::possibleChecks).mapNotNull { (it as? IrGetValue)?.immutableInitializer() }.toSet().ifEmpty { null }
    }.flatten().flatMap { possibleChecks(it).symbols() }.toSet()

private fun MutationContext.possibleChecks(code: IrElement): List<IrElement> {
    val elements = code.descendants()
    return elements - elements.flatMap(::valuesOnlyRead).toSet()
}

/** Returns the parts of [element] that read a value without being the reason for a smart cast of it. */
private fun MutationContext.valuesOnlyRead(element: IrElement): List<IrElement> = when {
    element is IrStringConcatenation -> element.arguments
    element is IrCall && element.origin != IrStatementOrigin.GET_PROPERTY &&
        element.symbol != builtIns.booleanNotSymbol && !element.canHaveContract() -> element.arguments.filterNotNull()
    else -> emptyList()
}.filter { it.isRead() }.flatMap { it.descendants() }

/** After `val c = a.b`, a check of `a.b` also counts for `c`. */
private fun List<IrElement>.originals(): List<IrElement> = flatMap { element ->
    (element as? IrGetValue)?.immutableInitializer()?.takeIf { it.isRead() }?.descendants()?.originals() ?: listOf(element)
}

private fun IrExpression.isRead(): Boolean = when (this) {
    is IrGetValue, is IrGetObjectValue -> true
    is IrCall -> origin == IrStatementOrigin.GET_PROPERTY && !canHaveContract() && arguments.all { it?.isRead() == true }
    else -> false
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.canHaveContract(): Boolean {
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
