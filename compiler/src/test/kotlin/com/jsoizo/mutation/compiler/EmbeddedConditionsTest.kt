package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

class EmbeddedConditionsTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun eachMutantChangesOnlyTheResultsOfItsOwnCondition() {
        val program = compile(
            directory,
            operators = listOf("condition", "logical-operand", "negation"),
            jvm = """
                val evaluated = mutableListOf<String>()
                fun seen(name: String, value: Boolean): Boolean { evaluated += name; return value }
                fun print(name: String, value: Any) {
                    println(name + " " + value + " " + evaluated.joinToString(""))
                    evaluated.clear()
                }

                fun choose(a: Boolean) = if (seen("a", a)) 1 else 2
                fun chain(a: Boolean, b: Boolean) = if (seen("a", a)) 1 else if (seen("b", b)) 2 else 3
                fun open(a: Boolean): Int { var result = 0; if (seen("a", a)) result = 1; return result }
                fun subject(x: Any) = when (x) { 1, 2 -> 1; is String if seen("g", x.length > 1) -> 2; else -> 3 }
                fun both(a: Boolean, b: Boolean) = seen("a", a) && seen("b", b)
                fun either(a: Boolean, b: Boolean) = seen("a", a) || seen("b", b)
                fun negated(a: Boolean) = !seen("a", a)
                fun equal(a: Int) = a == 1
                fun type(a: Any) = a is String
                fun contained(a: Int) = a !in 1..3

                fun main() {
                    print("choose", choose(true)); print("choose-not", choose(false))
                    print("chain", chain(false, true)); print("chain-not", chain(false, false))
                    print("open", open(true)); print("open-not", open(false))
                    print("subject", subject(2)); print("subject-guard", subject("ab")); print("subject-not", subject("a"))
                    print("both", both(true, true)); print("both-left", both(true, false)); print("both-right", both(false, true))
                    print("either-left", either(true, false)); print("either-right", either(false, true)); print("either", either(false, false))
                    print("negated", negated(true)); print("equal", equal(1)); print("type", type(1)); print("contained", contained(2))
                }
            """.trimIndent(),
        )
        val original = listOf(
            "choose 1 a", "choose-not 2 a", "chain 2 ab", "chain-not 3 ab", "open 1 a", "open-not 0 a",
            "subject 1 ", "subject-guard 2 g", "subject-not 3 g",
            "both true ab", "both-left false ab", "both-right false a",
            "either-left true a", "either-right true ab", "either false ab",
            "negated false a", "equal true ", "type false ", "contained false ",
        )
        val changedLines = listOf(
            listOf("choose 2 a"),
            listOf("choose-not 1 a"),
            // Only the second condition of the chain is ever true
            emptyList(),
            listOf("chain 1 a", "chain-not 1 a"),
            listOf("chain 3 ab"),
            listOf("chain-not 2 ab"),
            listOf("open 0 a"),
            listOf("subject 3 "),
            listOf("subject-guard 3 g"),
            listOf("both-left true a", "both true a"),
            listOf("both-right true ab"),
            listOf("either-right false a", "either false a"),
            listOf("either-left false ab"),
            listOf("negated true a"),
            listOf("equal false "),
            listOf("type true "),
            listOf("contained true "),
        )

        assertEquals(original, program.run(mutationId = null).output)
        val baseline = program.run(mutationId = 0)
        assertEquals(original, baseline.output)
        assertEquals(
            changedLines.map { changed ->
                original.map { line -> changed.firstOrNull { it.substringBefore(' ') == line.substringBefore(' ') } ?: line }
            },
            program.manifest.map { program.run(it.id).output },
        )
        // A mutant is reached only when it can change the result
        assertEquals(
            listOf(3),
            program.manifest.map { it.id }.filterNot { it in baseline.hits },
        )
    }

    @Test
    fun behavesLikeTheDisplayedReplacementWithAllOperatorsEmbedded() {
        val code = """
            val suspended = mutableListOf<() -> Unit>()
            suspend fun later(value: Boolean): Boolean = suspendCoroutineUninterceptedOrReturn { continuation ->
                suspended += { continuation.resume(value) }
                COROUTINE_SUSPENDED
            }
            suspend fun suspending(a: Int, b: Int): String =
                if (later(a < b) && (later(a == 0) || !later(b > 5))) "in" else if (later(a >= 9)) "above" else "out"
            fun runSuspending(a: Int, b: Int): String {
                var result = ""
                suspend { suspending(a, b) }.startCoroutine(Continuation(EmptyCoroutineContext) { result = it.getOrThrow() })
                while (suspended.size != 0) suspended.removeAt(0)()
                return result
            }

            fun nested(a: Int, b: Int, c: Int) = (a < b || b < c) && !(a == c) && (c > 0 || a > 0 && b > 0)
            fun lambdas(a: Int, b: Int, c: Int) = listOf(a, b, c).let { values ->
                if (values.any { it > 1 || it == a } && values.none { it < 0 }) values.count { it != 2 } else -1
            }
            fun expression(a: Int): String = "is " + (if (a > 1 && (if (a < 5) a == 3 else a in 7..8)) "yes" else "no")
            fun sideEffects(a: Int, b: Int, c: Int): String {
                val values = mutableListOf(b, c, a)
                val both = a < 1 && values.removeAt(0) <= values.removeAt(0)
                return values.toString() + both
            }
            inline fun inlined(a: Int, check: (Int) -> Boolean) = when { a > 1 && check(a) -> 1; !check(a) -> 2; else -> 3 }
            class Initialized(a: Int) {
                val flag: Boolean = a > 1 || a == 0
                val text: String
                init { text = if (flag && a <= 2) "small" else "large" }
            }
            fun fromTry(a: Int) = if (try { 2 / a > 1 } catch (e: ArithmeticException) { a !is Int }) "yes" else "no"
            fun early(a: Int, b: Int): Int {
                for (i in 0..3) {
                    if (i == a || i > b) continue
                    if (i < a || !(i <= b)) return i else if (i == 2) break
                }
                return -1
            }

            fun results(): String = (-1..2).flatMap { a -> (-1..2).flatMap { b -> (-1..2).map { c -> listOf(
                runSuspending(a, b + 4), nested(a, b, c), lambdas(a, b, c), expression(a + b + 6), sideEffects(a, b, c),
                inlined(a) { it < b }, Initialized(a).text, fromTry(a), early(a, b),
            ) } } }.toString()
        """.trimIndent()
        fun source(variants: List<String>) = buildString {
            appendLine("import kotlin.coroutines.*\nimport kotlin.coroutines.intrinsics.*")
            variants.forEachIndexed { index, variant -> appendLine("object Variant$index {\n$variant\n}") }
            appendLine("fun main() {")
            variants.indices.forEach { appendLine("println(Variant$it.results())") }
            appendLine("}")
        }

        val tested = listOf("condition", "logical-operand", "negation")
        val changes = compile(directory, operators = tested, jvm = source(listOf(code))).manifest.map { it - "id" }
        val program = compile(directory, jvm = source(listOf(code)))
        val idByChange = program.manifest.associate { it - "id" to it.id }
        val variants = changes.map { change ->
            fun offset(line: String, column: String): Int {
                // The imports and the object header take the first three lines
                val codeLine = change.number(line) - 4
                return code.lineSequence().take(codeLine).sumOf { it.length + 1 } + change.number(column) - 1
            }
            val start = offset("line", "column")
            assertEquals(change.text("original"), code.substring(start, offset("endLine", "endColumn")))
            code.replaceRange(start, offset("endLine", "endColumn"), change.text("replacement"))
        }
        val expected = compile(directory.resolve("variants").apply { mkdir() }, operators = tested, jvm = source(listOf(code) + variants))
            .run(mutationId = null).output

        assertEquals(expected.take(1), program.run(mutationId = null).output)
        assertEquals(expected.take(1), program.run(mutationId = 0).output)
        assertEquals(
            changes.zip(expected.drop(1)).joinToString("\n") { (change, output) -> "$change: $output" },
            changes.joinToString("\n") { "$it: ${program.run(idByChange.getValue(it)).output.single()}" },
        )
    }
}

private fun Map<String, JsonElement>.text(field: String) = getValue(field).jsonPrimitive.content
private fun Map<String, JsonElement>.number(field: String) = getValue(field).jsonPrimitive.int
