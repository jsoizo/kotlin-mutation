package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class IncrementMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun skipsUpdatesWithoutAMatchingFunction() {
        val manifest = compile(
            directory,
            operators = listOf("increment"),
            jvm = """
                class Version(val major: Int) { operator fun inc() = Version(major.inc()) }
                class Log { operator fun plusAssign(line: String) = Unit; operator fun minus(line: String) = Unit }
                fun others(names: MutableList<String>, log: Log) {
                    var version = Version(1)
                    version++
                    var text = "a"
                    text += 1
                    var entries = mapOf(1 to 1)
                    entries += 2 to 2
                    names += "b"
                    log += "c"
                    var number = 1
                    number = number + 1
                    number++
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("number++" to "number--"), manifest.changes())
    }
}
