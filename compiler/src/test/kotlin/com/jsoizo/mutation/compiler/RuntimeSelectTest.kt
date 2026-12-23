package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class RuntimeSelectTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun selectsOnlyTheActiveIdAndRecordsWhatWasReached() {
        val program = compile(
            directory,
            jvm = """
                import com.jsoizo.mutation.runtime.select
                fun main() = println(listOf(1, 2, 1, 65_535, 65_536, 65_536).map { select(it) })
            """.trimIndent(),
        )
        fun run(id: Int?) = program.run(id).let { it.output.single() to it.hits }

        assertEquals("[false, false, false, false, false, false]" to emptySet(), run(null))
        assertEquals("[false, false, false, false, false, false]" to setOf(1, 2, 65_535, 65_536), run(0))
        assertEquals("[true, false, true, false, false, false]" to setOf(1), run(1))
        assertEquals("[false, false, false, false, true, true]" to setOf(65_536), run(65_536))
        assertEquals("[false, false, false, false, false, false]" to emptySet(), run(3))
    }
}
