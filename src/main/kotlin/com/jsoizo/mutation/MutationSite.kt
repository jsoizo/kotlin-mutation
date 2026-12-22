package com.jsoizo.mutation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("com.jsoizo.mutation.MutationRunner.MutationSite")
internal data class MutationSite(
    val id: Int,
    val file: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val mutatorName: String,
    val original: String,
    val replacement: String,
) {
    init {
        require(listOf(id, line, column, endLine, endColumn).all { it > 0 }) { "mutant $id has a non-positive number" }
        require(listOf(file, mutatorName, original).none { it.isEmpty() }) { "mutant $id has an empty field" }
    }
}
