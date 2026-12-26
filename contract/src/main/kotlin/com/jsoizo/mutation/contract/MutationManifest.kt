package com.jsoizo.mutation.contract

import kotlinx.serialization.Serializable

/** The list of mutations that the compiler plugin writes for the Gradle plugin. */
@Serializable
data class MutationManifest(val mutations: Map<Int, Mutation>, val skippedSources: List<String>)

@Serializable
data class Mutation(
    val file: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val mutatorName: MutatorName,
    val original: String,
    val replacement: String,
)

/** The names in the reports. An operator can use several names, and several operators can share one. */
enum class MutatorName {
    ArithmeticOperator,
    AssignmentOperator,
    BooleanLiteral,
    CallRemoval,
    ConditionalExpression,
    CopyArgument,
    EqualityOperator,
    LogicalOperator,
    LoopJump,
    OptionalChaining,
    RangeOperator,
    SafeCast,
    UpdateOperator,
}
