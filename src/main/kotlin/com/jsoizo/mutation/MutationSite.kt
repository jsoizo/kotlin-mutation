package com.jsoizo.mutation

import kotlinx.serialization.Serializable

@Serializable
internal data class MutationManifest(val mutations: List<MutationSite>, val skippedSources: List<String>) {
    init {
        require(mutations.distinctBy { it.id }.size == mutations.size) { "duplicate mutant id" }
    }
}

@Serializable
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
