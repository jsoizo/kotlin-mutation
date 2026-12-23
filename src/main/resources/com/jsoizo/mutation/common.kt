package com.jsoizo.mutation.runtime

internal expect fun environment(name: String): String?
internal expect fun recordHit(directory: String, id: Int)

private const val BASELINE = 0
private const val NOT_RUNNING = -1

private val activeId = environment("KOTLIN_MUTATION_ID")?.toInt() ?: NOT_RUNNING
private val hitDirectory = environment("KOTLIN_MUTATION_HITS")

// recordHit is too slow to call each time an expression runs
private val recorded = BooleanArray(65_536)

internal fun select(id: Int): Boolean {
    val selected = id == activeId
    if (selected || activeId == BASELINE) recordOnce(id)
    return selected
}

private fun recordOnce(id: Int) {
    if (id < recorded.size && recorded[id]) return
    recordHit(requireNotNull(hitDirectory), id)
    if (id < recorded.size) recorded[id] = true
}
