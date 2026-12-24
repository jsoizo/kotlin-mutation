package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class IncrementMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun changesOnlyNumericPrimitives() {
        val manifest = compile(
            directory,
            operators = listOf("increment"),
            jvm = """
                class Version(val major: Int) { operator fun inc() = Version(major.inc()) }
                fun others(names: MutableList<String>) {
                    var char = 'a'
                    char++
                    char += 1
                    var unsigned = 1u
                    unsigned++
                    var text = "a"
                    text += 1
                    names += "b"
                    var version = Version(1)
                    version++
                    var number = 1
                    number = number + 1
                    number++
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("number++" to "number--"), manifest.changes())
    }
}
