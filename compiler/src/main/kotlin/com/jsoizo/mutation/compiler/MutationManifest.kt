package com.jsoizo.mutation.compiler

import java.io.File
import java.util.SortedSet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class Mutation(
    val file: String,
    val line: Int,
    val column: Int,
    val endLine: Int,
    val endColumn: Int,
    val mutatorName: String,
    val original: String,
    val replacement: String,
)

internal fun writeMutationManifests(manifest: File, ids: Map<Mutation, Int>, externalSources: SortedSet<String>) {
    manifest.parentFile?.mkdirs()
    val records = buildJsonArray {
        ids.forEach { (mutation, id) -> add(mutation.toJson(id)) }
    }
    manifest.writeText("$records\n")
    manifest.resolveSibling("${manifest.nameWithoutExtension}-external-sources.json")
        .writeText(Json.encodeToString(externalSources.toList()) + "\n")
}

private fun Mutation.toJson(id: Int): JsonObject = buildJsonObject {
    put("id", id)
    put("file", file)
    put("line", line)
    put("column", column)
    put("endLine", endLine)
    put("endColumn", endColumn)
    put("mutatorName", mutatorName)
    put("original", original)
    put("replacement", replacement)
}
