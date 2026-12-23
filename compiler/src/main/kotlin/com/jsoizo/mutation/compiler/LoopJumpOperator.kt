package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irBreak
import org.jetbrains.kotlin.ir.builders.irContinue
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrBreakContinue
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrContinue
import org.jetbrains.kotlin.ir.expressions.IrDoWhileLoop
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrValueAccessExpression
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.isMarkedNullable
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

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
    if (loop is IrDoWhileLoop && jump.isRequiredBy(loop.condition.descendants())) return null
    return jumpMutant(jump, "break", "continue") { ir.irContinue(loop) }
}

private fun MutationContext.continueMutant(jump: IrContinue): Mutant? {
    val loop = jump.loop
    if (loop.neverEnds() && !returnsUnit(loop) || jump.isRequiredBy(codeAfter(loop))) return null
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

/** After such a loop, the compiler requires no `return`, and a function that ends without one has undefined behavior on Native. */
private fun IrLoop.neverEnds(): Boolean =
    (condition as? IrConst)?.value == true && descendants().none { it is IrBreak && it.loop == this }

private fun MutationContext.returnsUnit(loop: IrLoop): Boolean =
    ancestorsOf(loop).filterIsInstance<IrFunction>().firstOrNull()?.returnType?.isUnit() ?: true

private fun MutationContext.codeAfter(loop: IrLoop): List<IrElement> =
    ancestorsOf(loop).takeWhile { it !is IrClass && it !is IrFile }.last()
        .descendants().filter { it.startOffset >= loop.endOffset }

private fun MutationContext.ancestorsOf(element: IrElement): Sequence<IrElement> = generateSequence(element, ::parentOf)

/** Whether [code] reads a variable that this jump can leave uninitialized, or has a smart cast that can come from the loop. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrBreakContinue.isRequiredBy(code: List<IrElement>): Boolean {
    val loopElements = loop.descendants()
    val declaredLater = loopElements.filterIsInstance<IrVariable>().filter { it.startOffset > startOffset }.map { it.symbol }
    val assigned = loopElements.filterIsInstance<IrSetValue>().map { it.symbol }
        .filter { (it.owner as? IrVariable)?.initializer == null }
    val uninitialized = (declaredLater + assigned).toSet()
    val used = loopElements.filterIsInstance<IrValueAccessExpression>().map { it.symbol }.toSet()

    return code.any { element ->
        when (element) {
            is IrGetValue -> element.symbol in uninitialized
            is IrTypeOperatorCall ->
                element.operator == IrTypeOperator.IMPLICIT_CAST && (element.argument as? IrGetValue)?.symbol in used
            // The operands of a primitive comparison have no IMPLICIT_CAST
            is IrCall -> element.arguments.withIndex().any { (index, argument) ->
                argument is IrGetValue && argument.symbol in used && argument.type.isMarkedNullable() &&
                    !element.symbol.owner.parameters[index].type.isMarkedNullable()
            }
            else -> false
        }
    }
}

private fun IrElement.descendants(): List<IrElement> = buildList {
    acceptVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            add(element)
            element.acceptChildrenVoid(this)
        }
    })
}
