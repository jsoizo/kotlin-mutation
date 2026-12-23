package com.jsoizo.mutation.compiler

import java.io.File
import java.util.SortedSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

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

internal fun writeMutationManifest(manifest: File, ids: Map<Mutation, Int>, skippedSources: SortedSet<String>) {
    manifest.parentFile?.mkdirs()
    val content = buildJsonObject {
        putJsonArray("mutations") { ids.forEach { (mutation, id) -> add(mutation.toJson(id)) } }
        putJsonArray("skippedSources") { skippedSources.forEach { add(it) } }
    }
    manifest.writeText("$content\n")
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
