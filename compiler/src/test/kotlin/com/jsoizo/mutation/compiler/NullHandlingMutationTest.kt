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
    fun recordsRangeAndReplacementOfTheWholeExpression() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                fun elvis(a: Int?) = a ?: 1
                fun safeCall(a: String?) = (a)?.trim()
                fun safeCast(a: Any) = (a) as? String
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 22, 1, 28, "a ?: 1", "1", mutatorName = "LogicalOperator"),
                record(2, 2, 28, 2, 39, "(a)?.trim()", "null", mutatorName = "OptionalChaining"),
                record(3, 3, 24, 3, 38, "(a) as? String", "null", mutatorName = "SafeCast"),
            ),
            manifest,
        )
    }

    @Test
    fun showsTheRightSideOfAnElvisAsWritten() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                fun early(a: Int?): Int { val b = a ?: return -1; return b }
                fun failing(a: Int?) = a ?: throw IllegalStateException("?:")
                fun commented(a: Int?, b: Int) = (a /* ?: */) /* ?: */ ?: /* b */ (b + 1) // end
                fun chained(a: Int?, b: Int?) = a ?: b ?: 0
                fun increment(a: Int?, b: Int): Int { var c = b; return a ?: c++ }
                fun static(a: String?) = a ?: System.getProperty(a ?: "b")
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "a ?: return -1" to "return -1",
                "a ?: throw IllegalStateException(\"?:\")" to "throw IllegalStateException(\"?:\")",
                "(a /* ?: */) /* ?: */ ?: /* b */ (b + 1)" to "(b + 1)",
                "a ?: b" to "b",
                "a ?: b ?: 0" to "0",
                "a ?: c++" to "c++",
                "a ?: System.getProperty(a ?: \"b\")" to "System.getProperty(a ?: \"b\")",
                "a ?: \"b\"" to "\"b\"",
            ),
            manifest.changes(),
        )
    }

    @Test
    fun mutatesEveryFormOfSafeCall() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                import java.io.File
                class Node(var value: Int, val next: Node?) { fun visit() {} }
                fun property(a: Node?) = a?.value
                fun unused(a: Node?) { a?.visit() }
                fun assign(a: Node?) { a?.value = 3 }
                fun addAssign(a: Node?) { a?.value += 3 }
                fun increment(a: Node?) { a?.value++ }
                fun scope(a: Node?) = a?.let { it.value + 1 }
                fun operator(a: List<Int>?) = a?.get(0)
                fun static(a: String) = File(a).parentFile?.name
                fun qualified() = java.lang.System /* comment */
                    .getProperty("key")?.length
                fun multiline(a: Node?) = a // ?.
                    ?.next
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "a?.value", "a?.visit()", "a?.value = 3", "a?.value += 3", "a?.value++", "a?.let { it.value + 1 }", "a?.get(0)",
                "File(a).parentFile?.name", "java.lang.System /* comment */\n    .getProperty(\"key\")?.length", "a // ?.\n    ?.next",
            ).map { it to "null" },
            manifest.changes(),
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
    fun mutatesBothOperatorsWhenTheirResultsDiffer() {
        val manifest = compile(
            directory,
            operators = nullOperators,
            jvm = """
                class Node(val value: Int, val next: Node?)
                fun notNull(a: Node?) = a?.next!!.value
                fun notNullThenElvis(a: Node?) = a?.next!!.next ?: a
                fun nullableReceiver(a: Node?) = a?.next.toString()
                fun elvisThenSafeCall(a: Node?, b: Node?) = (a ?: b)?.value
                fun rightOfElvis(a: Node?, b: Node?) = a ?: b?.next
                fun insideLambda(a: Node?) = a?.let { it.next?.value } ?: 0
                fun variable(a: Node?): Int { val b = a?.next; return b?.value ?: 0 }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "a?.next" to "null",
                "a?.next" to "null",
                "a?.next!!.next ?: a" to "a",
                "a?.next" to "null",
                "(a ?: b)?.value" to "null",
                "a ?: b" to "b",
                "a ?: b?.next" to "b?.next",
                "b?.next" to "null",
                "a?.let { it.next?.value } ?: 0" to "0",
                "it.next?.value" to "null",
                "a?.next" to "null",
                "b?.value ?: 0" to "0",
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
    fun eachMutantChangesOnlyItsOwnLine() {
        val program = compile(
            directory,
            operators = nullOperators,
            jvm = """
                import java.io.File
                import kotlin.coroutines.*

                val evaluated = mutableListOf<String>()
                fun <T> seen(name: String, value: T): T { evaluated += name; return value }

                class Node(var value: Int, val next: Node?) {
                    fun fail(): Nothing = throw IllegalStateException()
                    override fun toString() = "node" + value
                }
                @JvmInline value class Meters(val value: Int)
                @JvmInline value class Name(val value: String)

                fun smartCast(a: Node?): Int { val p = seen("a", a) ?: return -1; return p.value }
                fun receiverSmartCast(a: Node?): Int { a?.value ?: return -1; return a.value }
                fun failing(a: Node?) = try { (a ?: throw IllegalStateException()).value } catch (e: IllegalStateException) { -1 }
                fun nothing(a: Node?) = try { a?.fail() } catch (e: IllegalStateException) { "failed" }
                fun unused(a: Node?): Int { seen("b", a)?.value = 5; return a!!.value }
                fun assigned(a: Node?): Int { a?.value += 5; return a!!.value }
                inline fun <reified T> cast(a: Any) = seen("c", a) as? T
                tailrec fun last(a: Node): Node = last(a.next ?: return a)

                val waiting = ArrayDeque<() -> Unit>()
                suspend fun Node.load(): Int = suspendCoroutine { waiting += { it.resume(value) } }
                fun suspending(block: suspend () -> Any?): Any? {
                    var result: Any? = "unfinished"
                    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it.getOrThrow() })
                    while (waiting.isNotEmpty()) waiting.removeFirst()()
                    return result
                }

                fun main() {
                    val node = Node(1, Node(2, null))
                    val text: Any = "text"
                    val number: Any = 7
                    val meters: Meters? = Meters(3)
                    val name: Name? = Name("name")
                    val primitive: Int? = 4
                    println("smartCast " + smartCast(node))
                    println("receiverSmartCast " + receiverSmartCast(node))
                    println("failing " + failing(node))
                    println("nothing " + nothing(node))
                    println("unused " + unused(Node(1, null)))
                    println("assigned " + assigned(Node(1, null)))
                    println("reified " + cast<String>(text))
                    println("tailrec " + last(node))
                    println("platformCall " + File("a/b").parent?.length)
                    println("platformElvis " + (File("a/b").parent ?: "none"))
                    println("primitive " + (primitive ?: 0))
                    println("primitiveCall " + primitive?.plus(1))
                    println("primitiveCast " + (number as? Int))
                    println("valueClass " + (meters ?: Meters(0)))
                    println("valueClassCall " + meters?.value)
                    println("valueClassCast " + (Meters(3) as Any as? Meters))
                    println("nullableValueClass " + (name ?: Name("none")))
                    println("suspend " + suspending { node?.load() })
                    println("suspendElvis " + suspending { node.load() as Int? ?: Node(9, null).load() })
                    println("block " + node?.let { seen("d", it.value) })
                    println("evaluated " + evaluated.joinToString(""))
                }
            """.trimIndent(),
        )
        val original = listOf(
            "smartCast 1", "receiverSmartCast 1", "failing 1", "nothing failed", "unused 5", "assigned 6", "reified text",
            "tailrec node2", "platformCall 1", "platformElvis a", "primitive 4", "primitiveCall 5", "primitiveCast 7",
            "valueClass Meters(value=3)", "valueClassCall 3", "valueClassCast Meters(value=3)",
            "nullableValueClass Name(value=name)", "suspend 1", "suspendElvis 1", "block 1", "evaluated abcd",
        )
        val changedLines = listOf(
            """seen("a", a) ?: return -1""" to listOf("smartCast -1"),
            "a?.value ?: return -1" to listOf("receiverSmartCast -1"),
            "a ?: throw IllegalStateException()" to listOf("failing -1"),
            "a?.fail()" to listOf("nothing null"),
            """seen("b", a)?.value = 5""" to listOf("unused 1"),
            "a?.value += 5" to listOf("assigned 1"),
            """seen("c", a) as? T""" to listOf("reified null"),
            "a.next ?: return a" to listOf("tailrec node1"),
            """File("a/b").parent?.length""" to listOf("platformCall null"),
            """File("a/b").parent ?: "none"""" to listOf("platformElvis none"),
            "primitive ?: 0" to listOf("primitive 0"),
            "primitive?.plus(1)" to listOf("primitiveCall null"),
            "number as? Int" to listOf("primitiveCast null"),
            "meters ?: Meters(0)" to listOf("valueClass Meters(value=0)"),
            "meters?.value" to listOf("valueClassCall null"),
            "Meters(3) as Any as? Meters" to listOf("valueClassCast null"),
            """name ?: Name("none")""" to listOf("nullableValueClass Name(value=none)"),
            "node?.load()" to listOf("suspend null"),
            "node.load() as Int? ?: Node(9, null).load()" to listOf("suspendElvis 9"),
            """node?.let { seen("d", it.value) }""" to listOf("block null", "evaluated abc"),
        )

        assertEquals(original, program.run(mutationId = null).output)
        val baseline = program.run(mutationId = 0)
        assertEquals(original, baseline.output)
        assertEquals(program.manifest.map { it.id }.toSet(), baseline.hits)
        assertEquals(
            changedLines.map { (expression, changed) ->
                expression to original.map { line -> changed.find { it.substringBefore(' ') == line.substringBefore(' ') } ?: line }
            },
            program.manifest.map { it.text("original") to program.run(it.id).output },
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

    @Test
    fun combinesWithTheMutantsOfEveryOtherOperator() {
        val program = compile(
            directory,
            jvm = """
                class Item(val price: Int?, val note: Any)
                fun isCheap(a: Item?, limit: Int?) = (a?.price ?: 100) < (limit ?: 10)
                fun noteLength(a: Item?) = (a?.note as? String)?.let { if (it.length > 3) it.length else null } ?: 0
                fun note(a: Item?) = a?.note as? String
                fun main() {
                    val item = Item(10, "note")
                    println("cheap " + isCheap(item, 20))
                    println("limit " + isCheap(item, 10))
                    println("length " + noteLength(item))
                    println("note " + note(item))
                }
            """.trimIndent(),
        )
        val original = listOf("cheap true", "limit false", "length 4", "note note")

        assertEquals(original, program.run(mutationId = null).output)
        val baseline = program.run(mutationId = 0)
        assertEquals(original, baseline.output)

        fun output(original: String, replacement: String) =
            program.run(program.manifest.single { it.text("original") == original && it.text("replacement") == replacement }.id).output
        assertEquals(listOf("cheap false", "limit false", "length 4", "note note"), output("a?.price ?: 100", "100"))
        assertEquals(listOf("cheap false", "limit false", "length 4", "note note"), output("limit ?: 10", "10"))
        assertEquals(
            listOf("cheap true", "limit true", "length 4", "note note"),
            output("(a?.price ?: 100) < (limit ?: 10)", "(a?.price ?: 100) <= (limit ?: 10)"),
        )
    }
}
