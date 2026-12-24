package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBreak
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrLoop
import org.jetbrains.kotlin.ir.expressions.IrTry
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

/**
 * Whether the code after this element never runs, because the element always jumps, throws, or loops forever.
 * Some forms are not recognized, such as an endless loop inside `run { }`.
 */
internal fun IrElement.neverCompletes(): Boolean = when (this) {
    is IrLoop -> isEndless() && descendants().none { it is IrBreak && it.loop == this }
    is IrContainerExpression -> statements.any { it.neverCompletes() }
    is IrTypeOperatorCall -> argument.neverCompletes()
    is IrVariable -> initializer?.neverCompletes() == true
    is IrWhen -> branches.last() is IrElseBranch && branches.all { it.result.neverCompletes() }
    is IrTry -> finallyExpression?.neverCompletes() == true ||
        tryResult.neverCompletes() && catches.all { it.result.neverCompletes() }
    is IrExpression -> type.isNothing()
    else -> false
}

/** Such a loop can still end with a `break`. */
internal fun IrLoop.isEndless(): Boolean = (condition as? IrConst)?.value == true

/** Returns this element and all elements inside it. */
internal fun IrElement.descendants(): List<IrElement> = buildList {
    acceptVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            add(element)
            element.acceptChildrenVoid(this)
        }
    })
}
