package com.jsoizo.komutant.contract

import kotlinx.serialization.Serializable

/** The list of mutants that the compiler plugin writes for the Gradle plugin. */
@Serializable
public data class MutationManifest(
    public val mutations: List<ManifestEntry>,
    public val skippedSources: List<String>,
    public val unmatchedIncludes: List<String> = emptyList(),
    public val skippedMutations: List<SkippedMutation> = emptyList(),
    public val suppressedMutations: List<Mutation> = emptyList(),
) {
    init {
        val ids = mutableSetOf<Int>()
        for ((id, mutation) in mutations) {
            require(ids.add(id)) { "duplicate mutant id: $id" }
            require(id > 0) { "non-positive mutant id: $id" }
            require(mutation.line > 0 && mutation.column > 0 && mutation.endLine > 0 && mutation.endColumn > 0) {
                "mutant $id has a non-positive source position"
            }
            require(mutation.file.isNotEmpty() && mutation.original.isNotEmpty()) { "mutant $id has an empty field" }
        }
    }
}

/**
 * A place where the compiler plugin skipped one or more mutations because it did not recognize the compiled operator
 * shape.
 */
@Serializable
public data class SkippedMutation(public val file: String, public val line: Int, public val column: Int) {
    init {
        require(file.isNotEmpty()) { "skipped mutation has an empty file" }
        require(line > 0 && column > 0) { "skipped mutation in $file has a non-positive source position" }
    }
}

@Serializable public data class ManifestEntry(public val id: Int, public val mutation: Mutation)

@Serializable
public data class Mutation(
    public val file: String,
    public val line: Int,
    public val column: Int,
    public val endLine: Int,
    public val endColumn: Int,
    public val mutatorName: MutatorName,
    public val original: String,
    public val replacement: String,
)

/**
 * Mutation operator categories in reports. A mutation operator can use several categories, and several mutation
 * operators can share one.
 */
public enum class MutatorName {
    ArithmeticOperator,
    AssignmentOperator,
    BooleanLiteral,
    BooleanReturn,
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
