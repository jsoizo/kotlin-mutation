package com.jsoizo.mutation.compiler

import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.deepCopyWithSymbols
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.acceptVoid

private val integerLiteral = Regex("""-?\s*(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|[0-9][0-9_]*)""")

internal class BoundaryComparison(val call: IrCall, val mutation: Mutation)

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun findBoundaryComparisons(path: String, file: IrFile, builtIns: IrBuiltIns): List<BoundaryComparison> {
    val less = builtIns.lessFunByOperandType.getValue(builtIns.intClass)
    val entry = file.fileEntry
    val source by lazy {
        File(entry.name).readText().removePrefix("\uFEFF")
            .replace("\r\n", "\n").replace('\r', '\n')
    }

    fun IrExpression.text(): String? =
        if (startOffset >= 0 && endOffset in startOffset..source.length) {
            source.substring(startOffset, endOffset)
        } else {
            null
        }

    fun IrExpression.isIntLiteral(): Boolean =
        this is IrConst && type == builtIns.intType && text()?.let(integerLiteral::matches) == true

    fun IrExpression.isIntValueInSource(): Boolean =
        this is IrGetValue && isIntValueRead(builtIns.intType) &&
            text()?.removeSurrounding("`") == symbol.owner.name.asString()

    fun IrCall.isBoundaryComparison(): Boolean {
        if (symbol != less || origin != IrStatementOrigin.LT || text() == null) return false
        val lhs = arguments[0] ?: return false
        val rhs = arguments[1] ?: return false
        val supported = if (lhs.isIntValueInSource()) {
            rhs.isIntValueInSource() || rhs.isIntLiteral()
        } else {
            rhs.isIntValueInSource() && lhs.isIntLiteral()
        }
        return supported && source.lessThanOffset(lhs.endOffset, rhs.startOffset) != null
    }

    val calls = buildList {
        file.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                element.acceptChildrenVoid(this)
            }

            override fun visitValueParameter(declaration: IrValueParameter) {
                val default = declaration.defaultValue ?: return
                val function = declaration.parent as? IrFunction
                if (function?.isExpect == true) return

                val sourceFunction = (function?.metadata as? FirMetadataSource.Function)?.fir
                val sourceParameter = sourceFunction?.valueParameters?.firstOrNull { it.name == declaration.name }
                if (sourceParameter != null && sourceParameter.defaultValue == null) return

                default.acceptVoid(this)
            }

            override fun visitCall(expression: IrCall) {
                if (expression.isBoundaryComparison()) add(expression)
                super.visitCall(expression)
            }
        })
    }
    return calls.sortedBy { it.startOffset }.map { expression ->
        val position = entry.getLineAndColumnNumbers(expression.startOffset)
        val end = entry.getLineAndColumnNumbers(expression.endOffset)
        val operatorOffset = checkNotNull(
            source.lessThanOffset(
                checkNotNull(expression.arguments[0]).endOffset,
                checkNotNull(expression.arguments[1]).startOffset,
            ),
        )
        BoundaryComparison(
            expression,
            Mutation(
                path, position.line + 1, position.column + 1, end.line + 1, end.column + 1,
                "EqualityOperator",
                source.substring(expression.startOffset, expression.endOffset),
                source.substring(expression.startOffset, operatorOffset) + "<=" +
                    source.substring(operatorOffset + 1, expression.endOffset),
            ),
        )
    }
}

internal fun embedBoundaryMutations(
    file: IrFile,
    idsByCall: Map<IrCall, Int>,
    select: IrSimpleFunctionSymbol,
    pluginContext: IrPluginContext,
) {
    val builtIns = pluginContext.irBuiltIns
    val lessOrEqual = builtIns.lessOrEqualFunByOperandType.getValue(builtIns.intClass)
    file.transformChildren(object : IrElementTransformerVoid() {
        override fun visitCall(expression: IrCall): IrExpression {
            val id = idsByCall[expression] ?: return super.visitCall(expression)
            val builder = DeclarationIrBuilder(
                pluginContext, file.symbol, expression.startOffset, expression.endOffset,
            )
            val condition = builder.irCall(select).apply {
                arguments[0] = builder.irInt(id)
            }
            val replacement = builder.irCall(lessOrEqual).apply {
                arguments[0] = checkNotNull(expression.arguments[0]).deepCopyWithSymbols()
                arguments[1] = checkNotNull(expression.arguments[1]).deepCopyWithSymbols()
            }
            return builder.irIfThenElse(builtIns.booleanType, condition, replacement, expression)
        }
    }, null)
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrExpression.isIntValueRead(intType: IrType): Boolean {
    if (this !is IrGetValue || type != intType) return false
    val declaration = symbol.owner
    if (declaration.type != intType) return false
    return when (declaration) {
        is IrValueParameter -> declaration.kind == IrParameterKind.Regular
        is IrVariable -> declaration.origin.name == "DEFINED"
        else -> false
    }
}

private tailrec fun String.lessThanOffset(index: Int, endIndex: Int, commentDepth: Int = 0): Int? = when {
    index >= endIndex -> null
    startsWith("/*", index) -> lessThanOffset(index + 2, endIndex, commentDepth + 1)
    commentDepth > 0 && startsWith("*/", index) -> lessThanOffset(index + 2, endIndex, commentDepth - 1)
    commentDepth > 0 -> lessThanOffset(index + 1, endIndex, commentDepth)
    startsWith("//", index) -> lessThanOffset(indexOf('\n', index).takeIf { it >= 0 } ?: endIndex, endIndex)
    this[index] == '<' -> index
    else -> lessThanOffset(index + 1, endIndex)
}
