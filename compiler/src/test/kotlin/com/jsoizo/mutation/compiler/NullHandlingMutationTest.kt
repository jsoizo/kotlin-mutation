package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class NullHandlingMutationTest {
    @TempDir
    lateinit var directory: File

    private val nullOperators = listOf("elvis", "safe-call", "safe-cast")

    @Test
    fun mutatesFallbackThatUsesTheLeftSideAsNull() {
        val program = compile(
            directory,
            operators = nullOperators,
            jvm = """
                fun fallback(x: Nothing?) = "empty"
                fun required(x: String?) = x ?: fallback(x)
                fun generic(x: String?) = x ?: listOf(x)
                fun receiver(x: String?) = x ?: x.orEmpty()
                fun member(x: String?) = x ?: x.toString()
                fun main() {
                    println("required " + runCatching { required("a") }.getOrElse { it::class.simpleName })
                    println("generic " + generic("b"))
                    println("receiver " + receiver("c"))
                    println("member " + member("d"))
                }
            """.trimIndent(),
        )
        program.assertMutantOutputs(
            original = listOf("required a", "generic b", "receiver c", "member d"),
            ("x ?: fallback(x)" to "fallback(x)") to listOf("required ClassCastException"),
            ("x ?: listOf(x)" to "listOf(x)") to listOf("generic [b]"),
            ("x ?: x.orEmpty()" to "x.orEmpty()") to emptyList(),
            ("x ?: x.toString()" to "x.toString()") to emptyList(),
        )
    }

    @Test
    fun mutatesOnlyTheOuterOperatorWhenItGivesTheSameResult() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                class Node(var value: Int, val next: Node?) { fun load() = next }
                fun safeCallThenElvis(a: Node?) = a?.value ?: 0
                fun inParentheses(a: Node?) = ((a?.value)) ?: 0
                fun chain(a: Node?) = a?.next?.load()?.value
                fun assignment(a: Node?) { a?.next?.value = 1 }
                fun castThenSafeCall(a: Any) = (a as? Node)?.value
                fun castThenElvis(a: Any) = a as? Int ?: 0
                fun smartCast(a: Any?) = if (a is Node?) a?.next?.value else 0
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "a?.value ?: 0" to "0",
                "((a?.value)) ?: 0" to "0",
                "a?.next?.load()?.value" to "null",
                "a?.next?.value = 1" to "null",
                "(a as? Node)?.value" to "null",
                "a as? Int ?: 0" to "0",
                "a?.next?.value" to "null",
            ),
            manifest.changes(),
        )
    }

    @Test
    fun skipsNullChecksThatAreNotWrittenAsNullOperators() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                data class Generated(val a: String?, val b: Int?)
                fun branch(a: Int?) = if (a == null) null else a
                fun subject(a: Int?) = when (a) { null -> 1; else -> a }
                fun cast(a: Any) = a as String
                fun nullableCast(a: Any?) = a as String?
                fun plain(a: Int?) = a ?: 1
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("a ?: 1" to "1"), manifest.changes())
    }

    @Test
    fun evaluatesTheLeftSideThatAMutantTreatsAsNull() {
        val program = compile(
            directory,
            operators = nullOperators,
            jvm = """
                val evaluated = mutableListOf<String>()
                fun <T> seen(name: String, value: T): T { evaluated += name; return value }
                fun print(name: String, value: Any?) {
                    println(name + " " + value + " " + evaluated.joinToString(""))
                    evaluated.clear()
                }

                class Node(var value: Int)
                fun elvis(a: Node?): Int { val p = seen("a", a) ?: return -1; return p.value }
                fun receiverSmartCast(a: Node?): Int { a?.value ?: return -1; return a.value }
                fun assigned(a: Node): Int { seen("b", a as Node?)?.value = seen("c", 5); return a.value }
                inline fun <reified T> cast(a: Any) = seen("d", a) as? T
                fun main() {
                    print("elvis", elvis(Node(1)))
                    print("receiverSmartCast", receiverSmartCast(Node(1)))
                    print("assigned", assigned(Node(1)))
                    print("cast", cast<String>("text"))
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("elvis 1 a", "receiverSmartCast 1 ", "assigned 5 bc", "cast text d"),
            ("""seen("a", a) ?: return -1""" to "return -1") to listOf("elvis -1 a"),
            ("a?.value ?: return -1" to "return -1") to listOf("receiverSmartCast -1 "),
            ("""seen("b", a as Node?)?.value = seen("c", 5)""" to "null") to listOf("assigned 1 b"),
            ("""seen("d", a) as? T""" to "null") to listOf("cast null d"),
        )
    }

    @Test
    fun reachesNullChecksOnlyWithANonNullValueAndSafeCastsAlways() {
        val program = compile(
            directory,
            operators = nullOperators,
            jvm = """
                fun elvis(a: Int?) = a ?: 1
                fun safeCall(a: String?) = a?.length
                fun safeCast(a: Any?) = a as? Int
                fun main() {
                    println(elvis(null))
                    println(safeCall(null))
                    println(safeCast("text"))
                    if (System.getenv("KOTLIN_MUTATION_ID") == "1") println(elvis(2))
                    if (System.getenv("KOTLIN_MUTATION_ID") == "2") println(safeCall("text"))
                }
            """.trimIndent(),
        )

        assertEquals(listOf("a ?: 1", "a?.length", "a as? Int"), program.manifest.map { it.text("original") })
        val baseline = program.run(mutationId = 0)
        assertEquals(listOf("1", "null", "null"), baseline.output)
        assertEquals(setOf(3), baseline.hits)
        assertEquals(listOf("1", "null", "null", "1") to setOf(1), program.run(mutationId = 1).let { it.output to it.hits })
        assertEquals(listOf("1", "null", "null", "null") to setOf(2), program.run(mutationId = 2).let { it.output to it.hits })
    }
}
