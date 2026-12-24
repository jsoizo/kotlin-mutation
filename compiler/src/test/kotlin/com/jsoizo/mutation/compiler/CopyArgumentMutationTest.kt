package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun acceptsAnArgumentThatDoesNotMatchItsGenericType() {
        val program = compile(
            directory,
            operators = listOf("copy-argument"),
            jvm = """
                data class Box<T>(val value: T, val size: Int)
                fun update(box: Box<Int>, values: List<Int>) = box.copy(value = values[0], size = 2)
                @Suppress("UNCHECKED_CAST")
                fun main() = println("unchecked " + update(Box("a", 1) as Box<Int>, listOf("b") as List<Int>))
            """.trimIndent(),
        )
        val call = "box.copy(value = values[0], size = 2)"

        program.assertMutantOutputs(
            original = listOf("unchecked Box(value=b, size=2)"),
            (call to "box.copy(size = 2)") to listOf("unchecked Box(value=a, size=2)"),
            (call to "box.copy(value = values[0])") to listOf("unchecked Box(value=b, size=1)"),
        )
    }

    /** The JVM checks the receiver before the arguments only if a default argument is used. */
    @Test
    fun failsForANullReceiverFromJavaAtTheSamePlace() {
        val program = compile(
            directory,
            operators = listOf("copy-argument"),
            jvm = """
                import java.util.concurrent.atomic.AtomicReference
                data class User(val name: String, val age: Int)
                val seen = mutableListOf<Any?>()
                fun <T> see(value: T): T { seen += value; return value }
                fun every(user: AtomicReference<User>) = user.get().copy(name = see("b"), age = see(1))
                fun some(user: AtomicReference<User>) = user.get().copy(age = see(1))
                fun main() {
                    println("every " + runCatching { every(AtomicReference()) }.exceptionOrNull()?.javaClass?.simpleName + seen)
                    seen.clear()
                    println("some " + runCatching { some(AtomicReference()) }.exceptionOrNull()?.javaClass?.simpleName + seen)
                    println("present " + some(AtomicReference(User("a", 0))))
                }
            """.trimIndent(),
        )
        val every = """user.get().copy(name = see("b"), age = see(1))"""

        program.assertMutantOutputs(
            original = listOf("every NullPointerException[b, 1]", "some NullPointerException[]", "present User(name=a, age=1)"),
            (every to "user.get().copy(age = see(1))") to emptyList(),
            (every to """user.get().copy(name = see("b"))""") to emptyList(),
            ("user.get().copy(age = see(1))" to "user.get().copy()") to listOf("present User(name=a, age=0)"),
        )
    }

    @Test
    fun findsTheCopyFunctionOfALibraryClassWithAPrivateConstructor() {
        val library = compile(
            directory.resolve("library").apply { mkdirs() },
            jvm = """
                package library
                @ConsistentCopyVisibility
                data class Secret private constructor(val value: Int) {
                    fun copy(times: Long) = List(times.toInt()) { value }
                }
                @ExposedCopyVisibility
                data class Exposed private constructor(val value: Int)
            """.trimIndent(),
        ).classes
        val program = compile(
            directory,
            operators = listOf("copy-argument"),
            classpath = listOf(library),
            jvm = """
                fun another(secret: library.Secret) = secret.copy(times = 2)
                fun generated(exposed: library.Exposed) = exposed.copy(value = 2)
            """.trimIndent(),
        )

        assertEquals(listOf("exposed.copy(value = 2)" to "exposed.copy()"), program.manifest.changes())
    }
}
