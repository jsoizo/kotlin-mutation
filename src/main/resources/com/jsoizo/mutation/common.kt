package com.jsoizo.mutation.runtime

internal expect fun environment(name: String): String?
internal expect fun recordHit(directory: String, id: Int)

private val activeMutation = environment("KOTLIN_MUTATION_ID")?.let { id ->
    id.toInt() to requireNotNull(environment("KOTLIN_MUTATION_HITS"))
}

internal fun select(id: Int): Boolean {
    val (activeId, hitDirectory) = activeMutation ?: return false
    val selected = activeId == id
    if (activeId == 0 || selected) recordHit(hitDirectory, id)
    return selected
}
