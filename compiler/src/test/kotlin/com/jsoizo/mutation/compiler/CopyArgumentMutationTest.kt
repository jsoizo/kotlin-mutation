package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import org.junit.jupiter.api.io.TempDir

class CopyArgumentMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun evaluatesEveryArgumentOnceInTheWrittenOrder() {
        val program = compile(
            directory,
            operators = listOf("copy-argument"),
            jvm = """
                data class User(val name: String, val age: Int)
                val seen = mutableListOf<Any?>()
                fun <T> see(value: T): T { seen += value; return value }
                fun update(u: User, n: String?): User? = see(u).copy(age = see(1), name = see(n) ?: return null)
                fun main() {
                    println("copied " + update(User("a", 0), "b") + seen)
                    seen.clear()
                    println("returned " + update(User("a", 0), null) + seen)
                }
            """.trimIndent(),
        )
        val call = "see(u).copy(age = see(1), name = see(n) ?: return null)"
        val seen = "[User(name=a, age=0), 1, b]"

        program.assertMutantOutputs(
            original = listOf("copied User(name=b, age=1)$seen", "returned null[User(name=a, age=0), 1, null]"),
            (call to "see(u).copy(name = see(n) ?: return null)") to listOf("copied User(name=b, age=0)$seen"),
            (call to "see(u).copy(age = see(1))") to listOf("copied User(name=a, age=1)$seen"),
        )
    }
}
