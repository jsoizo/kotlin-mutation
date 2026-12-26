package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen

private class Negation(val mutatorName: MutatorName, val replacement: String)

internal val negationOperator = MutantFinder(
    enabledByDefault = true,
    find = { expression -> listOfNotNull(negationMutant(expression)) },
)

private fun MutationContext.negationMutant(expression: IrExpression): Mutant? {
    val range = rangeOf(expression) ?: return null
    val negation = when (expression) {
        is IrCall -> negationOf(expression, range)
        is IrTypeOperatorCall -> negationOf(expression, range)
        else -> null
    }
    if (negation == null || isConditionOrOperand(expression) || isNegated(expression)) return null
    if (breaksSmartCast(expression, true) || breaksSmartCast(expression, false)) return null
    return Mutant(negation.mutatorName, range, negation.replacement) { current -> ir.irNotEquals(current, select()) }
}

private fun MutationContext.isConditionOrOperand(expression: IrExpression): Boolean {
    val branch = parentOf(expression) as? IrBranch ?: return false
    return branch.condition === expression || (parentOf(branch) as? IrWhen)?.isLogical == true
}

/** Negating `a == b` in `!(a == b)` has the same effect as removing the `!`. */
private fun MutationContext.isNegated(expression: IrExpression): Boolean {
    val parent = parentOf(expression) as? IrCall ?: return false
    return parent.symbol == builtIns.booleanNotSymbol && rangeOf(parent)?.let(::removedNot) != null
}

private fun MutationContext.negationOf(call: IrCall, range: SourceRange): Negation? {
    // `a != b` compiles to `!(a == b)`, where both calls have the origin of `!=`
    val isNot = call.symbol == builtIns.booleanNotSymbol
    val (token, negated) = when (call.origin) {
        IrStatementOrigin.EQEQ -> "==" to "!="
        IrStatementOrigin.EQEQEQ -> "===" to "!=="
        IrStatementOrigin.IN -> "in" to "!in"
        IrStatementOrigin.EXCLEQ -> ("!=" to "==").takeIf { isNot }
        IrStatementOrigin.EXCLEQEQ -> ("!==" to "===").takeIf { isNot }
        IrStatementOrigin.NOT_IN -> ("!in" to "in").takeIf { isNot }
        else -> return if (isNot) removedNot(range) else null
    } ?: return null

    val comparison = if (isNot) call.arguments[0] as? IrCall ?: return null else call
    val operands = comparison.arguments.mapNotNull { argument -> argument?.let(::rangeOf) }.sortedBy { it.start }
    if (operands.size != 2) return null
    val replacement = replaceToken(range, SourceRange(operands[0].end, operands[1].start), token, negated) ?: return null
    return Negation(MutatorName.EqualityOperator, replacement)
}

private fun MutationContext.negationOf(check: IrTypeOperatorCall, range: SourceRange): Negation? {
    val (token, negated) = when (check.operator) {
        IrTypeOperator.INSTANCEOF -> "is" to "!is"
        IrTypeOperator.NOT_INSTANCEOF -> "!is" to "is"
        else -> return null
    }
    val argument = rangeOf(check.argument) ?: return null
    return replaceToken(range, SourceRange(argument.end, range.end), token, negated)?.let { Negation(MutatorName.EqualityOperator, it) }
}

/** `x.not()` calls the same function as `!x`. */
private fun MutationContext.removedNot(range: SourceRange): Negation? {
    val text = textOf(range)
    return if (text.startsWith('!')) Negation(MutatorName.BooleanLiteral, text.drop(1).trimStart()) else null
}
