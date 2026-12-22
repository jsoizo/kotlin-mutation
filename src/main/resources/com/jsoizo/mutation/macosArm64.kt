@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.jsoizo.mutation.runtime

import kotlinx.cinterop.toKString
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.getenv
import kotlin.native.concurrent.ThreadLocal

internal actual fun environment(name: String): String? = getenv(name)?.toKString()

@ThreadLocal
private val recorded = mutableSetOf<Int>()

internal actual fun recordHit(directory: String, id: Int) {
    if (recorded.add(id)) {
        val marker = checkNotNull(fopen("$directory/$id", "w"))
        check(fclose(marker) == 0)
    }
}
