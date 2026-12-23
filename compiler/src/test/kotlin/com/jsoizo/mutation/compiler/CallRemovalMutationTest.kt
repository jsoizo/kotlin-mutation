package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class CallRemovalMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun skipsTheCallAndItsArguments() {
        val program = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                fun checked(size: Int): String {
                    val log = mutableListOf<String>()
                    fun next(): Int { val added = log.add("next"); return log.size }
                    fun record(value: Int): Boolean = log.add("record" + value)
                    require(size > 0) { "size" }
                    record(next())
                    return log.joinToString()
                }
                fun branches(add: Boolean): Set<Int> {
                    val numbers = mutableSetOf(1)
                    if (add) numbers.add(2) else numbers.remove(1)
                    return numbers
                }
                class Resource(val log: MutableList<String>) {
                    fun name(): String { val added = log.add("name"); return "name" }
                    fun close() { log.clear() }
                    fun use(): List<String> {
                        try { name() } finally { log += "finally" }
                        return log
                    }
                }
                fun closed(): List<String> { val log = mutableListOf("open"); val closed = Resource(log).close(); return log }
                fun main() {
                    val printed = listOf(
                        "checked " + checked(1),
                        "rejected " + runCatching { checked(0) }.exceptionOrNull()?.message,
                        "added " + branches(true),
                        "removed " + branches(false),
                        "used " + Resource(mutableListOf()).use(),
                        "closed " + closed(),
                    ).forEach(::println)
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("checked next, record1", "rejected size", "added [1, 2]", "removed []", "used [name, finally]", "closed []"),
            ("require(size > 0) { \"size\" }" to "Unit") to listOf("rejected null"),
            ("record(next())" to "Unit") to listOf("checked "),
            ("numbers.add(2)" to "Unit") to listOf("added [1]"),
            ("numbers.remove(1)" to "Unit") to listOf("removed [1]"),
            ("log.clear()" to "Unit") to listOf("closed [open]"),
            ("name()" to "Unit") to listOf("used [finally]"),
        )
    }

    @Test
    fun removesCallsInEveryPositionWhereTheValueIsUnused() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                open class Base { open fun start() {} }
                class Server(val log: MutableList<Int>, val callback: () -> Unit) : Base() {
                    init { log.add(0) }
                    override fun start() { super.start(); (callback)(); callback.invoke() }
                    fun stop() { log.clear() }
                    fun loops() {
                        while (log.size > 9) log.clear()
                        do log.add(1) while (log.size < 5)
                        for (i in 1..2) log.add(i)
                    }
                    fun nested(n: Int) {
                        when (n) { 1 -> log.add(2); else -> { log.clear() } }
                        try { log.add(3) } catch (e: Exception) { log.add(4) }
                    }
                }
                infix fun Int.send(to: Int) {}
                fun lambdas(log: MutableList<Int>) {
                    listOf(1).forEach { log.add(it) }
                    val last = log.let { it.clear(); it.add(5) }
                    1 send 2
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "log.add(0)", "super.start()", "(callback)()", "callback.invoke()", "log.clear()",
                "log.clear()", "log.add(1)", "log.add(i)",
                "log.add(2)", "log.clear()", "log.add(3)", "log.add(4)",
                "listOf(1).forEach { log.add(it) }", "log.add(it)", "it.clear()", "1 send 2",
            ),
            manifest.map { it.text("original") },
        )
    }

    @Test
    fun keepsCallsWhoseRemovalWouldChangeMoreThanTheirEffect() {
        val program = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                fun fail(): Nothing = throw IllegalStateException()
                fun neverReturns(fails: Boolean): Int {
                    if (fails) error("x")
                    if (fails) { fail() }
                    run { return 1 }
                }
                fun initializes(): Int {
                    val x: Int
                    run { x = 1 }
                    var y: Int
                    run { run { y = 2 } }
                    var z = 0
                    run { z = 3 }
                    return x + y + z
                }
                fun main() { val printed = println("result " + (neverReturns(false) + initializes())) }
            """.trimIndent(),
        )

        program.assertMutantOutputs(listOf("result 7"), ("run { z = 3 }" to "Unit") to listOf("result 4"))
    }

    @Test
    fun keepsCallsThatPreventNonUnitFunctionsFromFallingThrough() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                fun cleanup(c: Boolean, log: MutableList<Int>): Int {
                    try { log.clear() } finally { run { while (true) { if (c) return 1 } } }
                }
                fun cleanupEvenWithUnreachableCode(c: Boolean, log: MutableList<Int>): Int {
                    run { while (true) { if (c) return 1 } }
                    log.clear()
                }
                fun nestedCleanup(c: Boolean): Int {
                    run { run { while (true) { if (c) return 1 } } }
                }
                fun localReturn(c: Boolean): Int {
                    run local@ { return@local }
                    while (true) { if (c) return 1 }
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("log.clear()", "log.clear()", "run local@ { return@local }"),
            manifest.map { it.text("original") },
        )
    }

    @Test
    fun removesCallsWithAnExitWhenTheRestOfTheFunctionNeverCompletes() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                fun thrown(l: List<Int>): Int { l.forEach { if (it > 1) return it }; throw IllegalStateException() }
                fun failed(l: List<Int>): Int { l.forEach { if (it > 2) return it }; error("none") }
                fun branches(l: List<Int>): Int { l.forEach { if (it > 3) return it }; if (l.isEmpty()) return 1 else return 2 }
                fun caught(l: List<Int>): Int {
                    l.forEach { if (it > 4) return it }
                    try { return l.first() } catch (e: Exception) { return 2 }
                }
                fun endless(l: List<Int>): Int { while (true) { l.forEach { if (it > 5) return it } } }
                fun beforeEndless(l: List<Int>): Int { l.forEach { if (it > 6) return it }; while (true) { if (l.size > 3) return 1 } }
                fun leftLoop(l: List<Int>): Int {
                    while (true) { l.forEach { if (it > 7) return it }; break }
                    l.run { while (true) { if (size > 1) return 1 } }
                }
            """.trimIndent(),
        ).manifest

        assertEquals((1..6).map { n -> "l.forEach { if (it > $n) return it }" }, manifest.map { it.text("original") })
    }

    @Test
    fun keepsTheLastCallOfAFunctionThatNeedsAResult() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                fun endless(c: Boolean): Int { run { while (true) { if (c) return 1 } } }
                fun build(): StringBuilder { StringBuilder().apply { append("x"); return this } }
                fun nested(c: Boolean, log: MutableList<Int>): Int {
                    if (c) { return 1 } else { log.run { while (true) { if (isEmpty()) return 3 } } }
                }
                fun cleaned(log: MutableList<Int>): Int { try { return 1 } finally { log.clear() } }
                class Built { constructor(log: MutableList<Int>) { log.add(4) } }
                fun early(c: Boolean): Int { run { if (c) return 1 }; return 2 }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("append(\"x\")", "log.clear()", "log.add(4)", "run { if (c) return 1 }"),
            manifest.map { it.text("original") },
        )
    }

    @Test
    fun skipsUsedValuesAssignmentsAndGeneratedCalls() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal"),
            jvm = """
                open class Base(n: Int)
                class Derived(var count: Int) : Base(maxOf(count, 1)) {
                    constructor() : this(minOf(1, 2))
                    val size by lazy { count }
                }
                fun used(d: Derived, names: MutableList<String>?, map: MutableMap<String, Int>): Boolean {
                    val first = if (d.count > 0) maxOf(1, 2) else minOf(1, 2)
                    d.count = maxOf(first, 3)
                    map["a"] = 1
                    map += "b" to 2
                    d.size
                    names?.clear()
                    names ?: map.clear()
                    for ((key, value) in map) { val text = "${'$'}key ${'$'}{value}" }
                    map.clear()
                    return map.isEmpty()
                }
                fun unsigned(n: Int): UInt = n.toUInt()
                fun valueClass(c: Boolean) { if (c) unsigned(1) else unsigned(2) }
                fun expressionBody(names: MutableList<String>) = names.clear()
                fun returned(names: MutableList<String>) { return names.clear() }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf(record(1, 15, 5, 15, 16, "map.clear()", "Unit", mutatorName = "CallRemoval")), manifest)
    }
}
