package com.jsoizo.mutation.runtime

internal expect fun environment(name: String): String
internal expect fun recordHit(id: Int)

private val activeId = environment("KOTLIN_MUTATION_ID").toInt()
internal val hitDirectory = environment("KOTLIN_MUTATION_HITS")

internal fun select(id: Int): Boolean {
    val selected = activeId == id
    if (activeId == 0 || selected) recordHit(id)
    return selected
}
