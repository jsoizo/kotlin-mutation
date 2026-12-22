package com.jsoizo.mutation.compiler

import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.deepCopyWithSymbols
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.FqName

private val integerLiteral = Regex("""-?\s*(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|[0-9][0-9_]*)""")

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class BoundaryMutation(
    private val manifest: File,
    sourceRoot: File,
    toolsRoot: File?,
) : IrGenerationExtension {
    private val sourceRoot = sourceRoot.canonicalFile.toPath()
    private val toolsRoot = toolsRoot?.canonicalFile?.toPath()

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val builtIns = pluginContext.irBuiltIns
        val less = builtIns.lessFunByOperandType.getValue(builtIns.intClass)
        val lessOrEqual = builtIns.lessOrEqualFunByOperandType.getValue(builtIns.intClass)
        val mutationIds = linkedMapOf<Location, Int>()
        val select by lazy {
            val name = FqName("com.jsoizo.mutation.runtime.select")
            moduleFragment.files.asSequence()
                .flatMap { it.declarations }
                .filterIsInstance<IrSimpleFunction>()
                .singleOrNull { function ->
                    function.fqNameWhenAvailable == name && function.returnType == builtIns.booleanType &&
                        function.parameters.singleOrNull()?.type == builtIns.intType
                }?.symbol ?: error("Kotlin Mutation requires a top-level com.jsoizo.mutation.runtime.select(Int): Boolean")
        }

        val files = moduleFragment.files.mapNotNull { file ->
            val source = File(file.fileEntry.name).canonicalFile
            val path = source.toPath()
            if (path.startsWith(sourceRoot) && toolsRoot?.let(path::startsWith) != true && source.isFile) {
                sourceRoot.relativize(path).toFile().invariantSeparatorsPath to file
            } else {
                null
            }
        }.sortedBy { (path, _) -> path }

        for ((path, file) in files) {
            val entry = file.fileEntry
            val source by lazy {
                File(entry.name).readText().removePrefix("\uFEFF")
                    .replace("\r\n", "\n").replace('\r', '\n')
            }

            fun IrExpression.isIntLiteral(): Boolean =
                this is IrConst && type == builtIns.intType && startOffset >= 0 &&
                    endOffset in startOffset..source.length &&
                    integerLiteral.matches(source.substring(startOffset, endOffset))

            fun IrCall.isBoundaryComparison(): Boolean {
                if (symbol != less || origin != IrStatementOrigin.LT || startOffset < 0) return false
                val lhs = arguments[0] ?: return false
                val rhs = arguments[1] ?: return false
                return if (lhs.isIntValueRead(builtIns.intType)) {
                    rhs.isIntValueRead(builtIns.intType) || rhs.isIntLiteral()
                } else {
                    rhs.isIntValueRead(builtIns.intType) && lhs.isIntLiteral()
                }
            }

            val candidates = mutableListOf<IrCall>()
            file.acceptChildrenVoid(object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) {
                    element.acceptChildrenVoid(this)
                }

                override fun visitCall(expression: IrCall) {
                    if (expression.isBoundaryComparison()) {
                        candidates += expression
                    }
                    super.visitCall(expression)
                }
            })
            if (candidates.isEmpty()) continue

            val idsByCall = candidates.sortedBy { it.startOffset }.associateWith { expression ->
                val position = entry.getLineAndColumnNumbers(expression.startOffset)
                val location = Location(path, position.line + 1, position.column + 1)
                mutationIds.getOrPut(location) { mutationIds.size + 1 }
            }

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

        manifest.parentFile?.mkdirs()
        manifest.writeText(mutationIds.entries.joinToString(",\n", "[\n", "\n]\n") { (location, id) ->
            location.json(id)
        })
    }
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

private data class Location(val file: String, val line: Int, val column: Int) {
    fun json(id: Int): String = """  {"id":$id,"file":${file.jsonString()},"line":$line,"column":$column}"""
}

private fun String.jsonString(): String = buildString {
    append('"')
    for (character in this@jsonString) {
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            in '\u0000'..'\u001f' -> append("\\u").append(character.code.toString(16).padStart(4, '0'))
            else -> append(character)
        }
    }
    append('"')
}
