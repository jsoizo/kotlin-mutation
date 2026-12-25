package com.jsoizo.mutation.compiler

import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.IrBlockBuilder
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFieldAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrMemberAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrTypeSystemContextImpl
import org.jetbrains.kotlin.ir.util.eraseTypeParameters
import org.jetbrains.kotlin.ir.util.implicitCastIfNeededTo
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.CallableId

internal val mutationOperators = listOf(
    boundaryOperator,
    conditionOperator,
    logicalOperandOperator,
    negationOperator,
    elvisOperator,
    safeCallOperator,
    safeCastOperator,
    callRemovalOperator,
    booleanLiteralOperator,
    arithmeticOperator,
    incrementOperator,
    rangeOperator,
    loopJumpOperator,
    copyArgumentOperator,
)

internal class MutationOperator(
    val id: String,
    val enabledByDefault: Boolean,
    val find: MutationContext.(IrExpression) -> List<Mutant>,
)

/** [embed] receives the expression as already wrapped by the other mutants of the same expression. */
internal class Mutant(
    val mutatorName: String,
    val range: SourceRange,
    val replacement: String,
    val embed: MutationBuilder.(current: IrExpression) -> IrExpression,
)

internal data class SourceRange(val start: Int, val end: Int)

internal class MutationContext(
    val source: String,
    val builtIns: IrBuiltIns,
    private val parents: Map<IrElement, IrElement>,
    val functionsNamed: (CallableId) -> Collection<IrSimpleFunctionSymbol>,
    val skipsRequiredCode: Boolean,
    val excludedCalls: List<Regex>,
) {
    val typeSystem = IrTypeSystemContextImpl(builtIns)
    private val qualifiedStarts by lazy { source.qualifiedNameStarts() }

    fun parentOf(element: IrElement): IrElement? = parents[element]

    /** The IR range of `(a).b()` or `System.b()` covers only `b()`, so this extends the range to the start of `(a)` or `System`. */
    fun rangeOf(element: IrElement): SourceRange? {
        if (element is IrTypeOperatorCall && element.operator.name.startsWith("IMPLICIT_")) return rangeOf(element.argument)
        val own = SourceRange(element.startOffset, element.endOffset)
        if (own.start < 0 || own.end !in own.start..source.length) return null
        val receiver = element.operands().mapNotNull(::rangeOf).filter { it.end <= own.start }.minByOrNull { it.start }
            ?: return own.copy(start = qualifiedStarts[own.start] ?: own.start)

        val closing = source.codeOffsets(SourceRange(receiver.end, own.start)).count { source[it] == ')' }
        val start = generateSequence(receiver.start) { source.lastIndexOf('(', it - 1) }.elementAt(closing)
        return own.copy(start = start).takeIf { start >= 0 }
    }

    fun textOf(range: SourceRange): String = source.substring(range.start, range.end)

    /** Returns the text of [range] after replacing the first [token] in [searched] that is not inside a comment. */
    fun replaceToken(range: SourceRange, searched: SourceRange, token: String, replacement: String): String? {
        val found = findToken(searched, token) ?: return null
        return textOf(range.copy(end = found.start)) + replacement + textOf(range.copy(start = found.end))
    }

    /** Returns the text of [searched] from the first code after the first [token] that is not inside a comment. */
    fun textAfterToken(searched: SourceRange, token: String): String? {
        val found = findToken(searched, token) ?: return null
        return source.codeOffsets(searched.copy(start = found.end))
            .firstOrNull { !source[it].isWhitespace() }
            ?.let { textOf(searched.copy(start = it)) }
    }

    /** Returns the range of the first [token] in [searched] that is not inside a comment, including its backticks. */
    fun findToken(searched: SourceRange, token: String): SourceRange? {
        if (searched.start >= searched.end) return null
        val lexer = KotlinLexer().apply { start(source, searched.start, searched.end) }
        val boundaries = buildList {
            while (lexer.tokenType != null) {
                add(lexer.tokenStart)
                lexer.advance()
            }
            add(searched.end)
        }
        // The lexer splits `?:` into two tokens, so the end of the match can be the end of a later token
        return boundaries.firstNotNullOfOrNull { start ->
            listOf(token, "`$token`").map { SourceRange(start, start + it.length) to it }
                .firstOrNull { (range, text) -> source.startsWith(text, start) && range.end in boundaries }?.first
        }
    }
}

internal fun IrCall.operatorReceiver(): IrExpression? =
    argumentOf(IrParameterKind.ExtensionReceiver) ?: argumentOf(IrParameterKind.DispatchReceiver)

internal fun IrCall.operatorArgument(): IrExpression? = argumentOf(IrParameterKind.Regular)

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrCall.argumentOf(kind: IrParameterKind): IrExpression? =
    symbol.owner.parameters.singleOrNull { it.kind == kind }?.let { arguments[it] }

private fun IrElement.operands(): List<IrExpression> = when (this) {
    is IrMemberAccessExpression<*> -> arguments.filterNotNull()
    is IrFieldAccessExpression -> listOfNotNull(receiver)
    is IrBlock -> listOfNotNull((statements.firstOrNull() as? IrVariable)?.initializer.takeIf { origin == IrStatementOrigin.SAFE_CALL })
    else -> emptyList()
}

private fun String.qualifiedNameStarts(): Map<Int, Int> = buildMap {
    val lexer = KotlinLexer()
    lexer.start(this@qualifiedNameStarts)
    var nameStart: Int? = null
    var qualifierStart: Int? = null
    while (lexer.tokenType != null) {
        val token = lexer.tokenType
        if (token !in KtTokens.WHITE_SPACE_OR_COMMENT_BIT_SET) {
            if (token == KtTokens.IDENTIFIER) {
                qualifierStart?.let { put(lexer.tokenStart, it) }
                nameStart = qualifierStart ?: lexer.tokenStart
                qualifierStart = null
            } else {
                qualifierStart = nameStart.takeIf { token == KtTokens.DOT }
                nameStart = null
            }
        }
        lexer.advance()
    }
}

private fun String.codeOffsets(range: SourceRange): Sequence<Int> = sequence {
    var index = range.start
    var commentDepth = 0
    while (index < range.end) {
        when {
            startsWith("/*", index) -> { commentDepth++; index += 2 }
            commentDepth > 0 && startsWith("*/", index) -> { commentDepth--; index += 2 }
            commentDepth > 0 -> index++
            startsWith("//", index) -> index = indexOf('\n', index).takeIf { it >= 0 } ?: range.end
            else -> yield(index++)
        }
    }
}

internal class MutationBuilder(
    val ir: IrBlockBuilder,
    private val select: IrSimpleFunctionSymbol,
    private val id: Int,
) {
    fun select(): IrExpression = ir.irCall(select).apply { arguments[0] = ir.irInt(id) }

    /** Evaluates the arguments of [call] once, before every mutant of the expression, so that other calls can read them. */
    @OptIn(UnsafeDuringIrConstructionAPI::class)
    fun moveArgumentsToTemporaries(call: IrCall): List<IrVariable?> = call.arguments.mapIndexed { index, argument ->
        val parameter = call.symbol.owner.parameters[index]
        val value = argument ?: return@mapIndexed null
        val temporary = if (parameter.kind == IrParameterKind.DispatchReceiver) {
            // A null receiver from Java must fail only in the call, after the next argument is evaluated.
            // With a default argument, the JVM passes the receiver to a static function and checks it first.
            // On the JVM, a protected function of another package is accessible only through the type of the subclass.
            ir.irTemporary(if (null in call.arguments) value else value.withoutNullCheck(), irType = value.type)
        } else {
            // The call converts each argument to the erased type of its parameter, so a wrong value fails at the same place
            ir.irTemporary(value, irType = parameter.type.eraseTypeParameters())
        }
        temporary.also { call.arguments[index] = ir.irGet(it) }
    }

    /**
     * Calls [changedFunction] with the arguments of [call] instead of evaluating [current] while the mutant is active.
     * The argument at [omitted] is evaluated but not passed.
     */
    fun callInstead(
        call: IrCall,
        changedFunction: IrSimpleFunctionSymbol,
        current: IrExpression,
        omitted: Int? = null,
    ): IrExpression {
        val operands = moveArgumentsToTemporaries(call)
        val changedCall = ir.irCall(changedFunction, call.type).apply {
            operands.forEachIndexed { index, operand -> if (index != omitted) arguments[index] = operand?.let(ir::irGet) }
            call.typeArguments.forEachIndexed { index, type -> typeArguments[index] = type }
        }
        return ir.irIfThenElse(call.type, select(), changedCall, current)
    }

    /** Uses the argument of [call] at [index] instead of evaluating [current] while the mutant is active. */
    fun useInstead(call: IrCall, index: Int, current: IrExpression): IrExpression {
        val operand = checkNotNull(moveArgumentsToTemporaries(call)[index])
        return ir.irIfThenElse(call.type, select(), ir.irGet(operand).implicitCastIfNeededTo(call.type), current)
    }
}

private fun IrExpression.withoutNullCheck(): IrExpression =
    if (this is IrTypeOperatorCall && operator == IrTypeOperator.IMPLICIT_NOTNULL) argument else this
