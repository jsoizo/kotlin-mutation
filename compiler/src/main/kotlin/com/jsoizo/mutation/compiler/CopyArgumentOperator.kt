package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.renderer.render

internal val copyArgumentOperator = MutationOperator(
    id = "copy-argument",
    enabledByDefault = true,
    find = { expression -> (expression as? IrCall)?.let(::copyArgumentMutants).orEmpty() },
)

/** [range] is the text between the commas around the argument, including its name. */
private class WrittenArgument(val index: Int, val name: String, val range: SourceRange, val isNamed: Boolean)

private fun MutationContext.copyArgumentMutants(call: IrCall): List<Mutant> {
    if (!call.copiesDataClass() || call.arguments.any { it?.type?.isNothing() == true }) return emptyList()
    if (isValueUnused(call)) return emptyList()
    val range = rangeOf(call) ?: return emptyList()
    val list = argumentListOf(call, range) ?: return emptyList()
    val arguments = writtenArguments(call, list) ?: return emptyList()

    return arguments.map { omitted ->
        val kept = arguments.filter { it !== omitted }.map { argument ->
            val text = textOf(argument.range)
            // Arguments after the omitted one would move to its position
            if (argument.isNamed || argument.range.start < omitted.range.start) text else " ${argument.name} = ${text.trimStart()}"
        }
        val written = if (omitted === arguments.first()) kept.joinToString(",").trimStart() else kept.joinToString(",")
        val replacement = textOf(range.copy(end = list.start)) + written + ")"
        Mutant("CopyArgument", range, replacement) { current -> callInstead(call, call.symbol, current, omitted.index) }
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.copiesDataClass(): Boolean {
    val function = symbol.owner
    val copied = (function.parent as? IrClass)?.takeIf { it.isData } ?: return false
    val parameters = function.parameters.drop(1)
    // Without an argument, the call could mean another `copy` of the class
    return function.name.asString() == "copy" && copied.functions.count { it.name == function.name } == 1 &&
        parameters.all { it.defaultValue != null } &&
        parameters.map { it.name } == copied.primaryConstructor?.parameters?.map { it.name }
}

/** Returns the range between the parentheses of `copy(…)`. */
private fun MutationContext.argumentListOf(call: IrCall, range: SourceRange): SourceRange? {
    if (source[range.end - 1] != ')') return null
    // The range of an implicit receiver can be the whole call
    val receiverEnd = call.arguments[0]?.let(::rangeOf)?.end?.takeIf { it in range.start..<range.end }
    val name = findToken(SourceRange(receiverEnd ?: range.start, range.end), "copy") ?: return null
    val open = findToken(SourceRange(name.end, range.end), "(") ?: return null
    return SourceRange(open.end, range.end - 1)
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.writtenArguments(call: IrCall, list: SourceRange): List<WrittenArgument>? {
    val values = call.arguments.withIndex().drop(1).mapNotNull { (index, argument) -> argument?.let { index to it } }
        .map { (index, argument) -> index to (rangeOf(argument) ?: return null) }
        .sortedBy { (_, value) -> value.start }
    val commas = values.zipWithNext { (_, value), (_, next) ->
        findToken(SourceRange(value.end, next.start), ",") ?: return null
    }
    return values.mapIndexed { position, (index, value) ->
        val start = commas.getOrNull(position - 1)?.end ?: list.start
        val end = commas.getOrNull(position)?.start ?: list.end
        val isNamed = findToken(SourceRange(start, value.start), "=") != null
        WrittenArgument(index, call.symbol.owner.parameters[index].name.render(), SourceRange(start, end), isNamed)
    }
}
