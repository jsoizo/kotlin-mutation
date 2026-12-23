package com.jsoizo.mutation.runtime

import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal actual fun environment(name: String): String? = System.getProperty(name) ?: System.getenv(name)

private val recorded = ConcurrentHashMap.newKeySet<Int>()

internal actual fun recordHit(directory: String, id: Int) {
    if (recorded.add(id)) File(directory, id.toString()).createNewFile()
}
