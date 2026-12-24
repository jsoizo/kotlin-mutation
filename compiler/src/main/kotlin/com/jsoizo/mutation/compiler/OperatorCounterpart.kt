package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrPackageFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.isInlineParameter
import org.jetbrains.kotlin.ir.util.isSubtypeOf
import org.jetbrains.kotlin.ir.util.makeTypeParameterSubstitutionMap
import org.jetbrains.kotlin.ir.util.substitute
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name

/**
 * Finds the operator [name] that can be called with the arguments of [call]: it is declared in the same class or package,
 * takes the same parameters, and returns the same type. Only the extension receiver may have a supertype, because
 * `Collection<T>.plus(T)` pairs with `Iterable<T>.minus(T)`.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun MutationContext.counterpartOf(call: IrCall, name: String): IrSimpleFunctionSymbol? {
    val original = call.symbol.owner
    // A lambda is inlined only as a direct argument, and it can contain a `return` that works only when inlined
    if (original.parameters.any { it.isInlineParameter() }) return null
    val declared = when (val parent = original.parent) {
        is IrClass -> parent.declarations.filterIsInstance<IrSimpleFunction>().filter { it.name.asString() == name }
        is IrPackageFragment ->
            functionsNamed(CallableId(parent.packageFqName, Name.identifier(name))).map { it.owner }.filter { !it.isExpect }
        else -> return null
    }
    val receiverTypes = declared
        .filter { it.isOperator && accepts(original, it) && canCall(it, call) }
        .associateWith { it.receiverTypeFor(original) }
    return receiverTypes.entries.singleOrNull { (_, type) ->
        type == null || receiverTypes.values.all { it != null && type.isSubtypeOf(it, typeSystem) }
    }?.key?.symbol
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.accepts(original: IrSimpleFunction, changed: IrSimpleFunction): Boolean {
    if (changed.isSuspend != original.isSuspend) return false
    if (changed.parameters.map { it.kind } != original.parameters.map { it.kind }) return false
    if (changed.typeParameters.size != original.typeParameters.size) return false
    val typeParameters = makeTypeParameterSubstitutionMap(changed, original)
    val hasFittingBounds = changed.typeParameters.zip(original.typeParameters).all { (own, given) ->
        (given.isReified || !own.isReified) &&
            own.superTypes.all { given.defaultType.isSubtypeOf(it.substitute(typeParameters), typeSystem) }
    }
    return hasFittingBounds && changed.returnType.substitute(typeParameters) == original.returnType &&
        changed.parameters.zip(original.parameters).all { (own, given) ->
            val type = own.type.substitute(typeParameters)
            when (own.kind) {
                IrParameterKind.DispatchReceiver -> true
                IrParameterKind.ExtensionReceiver -> given.type.isSubtypeOf(type, typeSystem)
                IrParameterKind.Context, IrParameterKind.Regular -> type == given.type
            }
        }
}

private fun IrSimpleFunction.receiverTypeFor(original: IrSimpleFunction): IrType? =
    parameters.singleOrNull { it.kind == IrParameterKind.ExtensionReceiver }
        ?.type?.substitute(makeTypeParameterSubstitutionMap(this, original))

/** Returns whether code at [call], which can call the original function, can also call [changed]. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun MutationContext.canCall(changed: IrSimpleFunction, call: IrCall): Boolean {
    val original = call.symbol.owner
    val enclosing = generateSequence<IrElement>(call, ::parentOf)
    // The body of an inline function can be copied to a place that cannot access the function
    val canBeCopied = enclosing.any { it is IrFunction && it.isInline }
    return when (changed.visibility) {
        DescriptorVisibilities.PUBLIC -> true
        // Only the functions of the compiled module have a file
        DescriptorVisibilities.INTERNAL -> changed.fileOrNull != null && !canBeCopied
        original.visibility -> changed.parent == original.parent
        else -> changed.parent in enclosing && !canBeCopied
    }
}
