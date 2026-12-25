package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class CallRemovalMutationTest {
    @TempDir
    lateinit var directory: File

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
                fun leftLoop(l: List<Int>): Int {
                    while (true) { l.forEach { if (it > 7) return it }; break }
                    l.run { while (true) { if (size > 1) return 1 } }
                }
                fun unreachableJumps(c: Boolean, l: List<Int>): Int {
                    if (c) { while (true) { run { while (true) { if (l.size > 1) return 1 } }; break } }
                    else { l.run { if (c) { run { while (true) { if (size > 2) return 1 } }; return@run } else { return 2 } } }
                }
                fun anonymousFunction(c: Boolean, l: List<Int>): Int {
                    run(fun() { if (c) { run { while (true) { if (l.size > 1) error("") } }; return } else { while (true) {} } })
                }
                fun uninitialized(c: Boolean, d: Boolean, l: List<Int>): Int {
                    if (c) { val y: Int; if (d) { run { while (true) { if (l.size > 1) return 1 } } } else { y = 2 }; return y }
                    else { return 3 }
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("log.clear()", "log.clear()", "run local@ { return@local }"),
            manifest.map { it.text("original") },
        )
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
                    val array = arrayOf("a")
                    array[0] = "b"
                    array.set(0, "c")
                    val ints = IntArray(1)
                    ints[0] = 1
                    val unsignedInts = UIntArray(1)
                    unsignedInts[0] = 1u
                    val list = mutableListOf(1)
                    list[0] += 1
                    list[0]++
                    var readOnly = listOf(1)
                    readOnly += 2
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

        assertEquals(listOf(record(1, 25, 5, 25, 16, "map.clear()", "Unit", mutatorName = "CallRemoval")), manifest)
    }

    @Test
    fun keepsExcludedCallsAndChangesTheirArguments() {
        val manifest = compile(
            directory,
            operators = listOf("call-removal", "arithmetic"),
            excludedCalls = listOf("kotlin.require", "log.Logger.debug", "kotlin.collections.*.add", "Audit.*"),
            jvm = """
                package log
                interface Logger { fun debug(message: String); fun warn(message: String) }
                abstract class BaseLogger : Logger { override fun debug(message: String) {} }
                class FileLogger : BaseLogger() { override fun warn(message: String) {} }
                object Audit { fun record() {} }
                fun debug(message: String) {}
                fun requirePositive(n: Int) {}
                fun f(n: Int, logger: Logger, file: FileLogger, list: MutableList<Int>) {
                    require(n + 1 > 0)
                    requirePositive(n)
                    logger.debug("a")
                    file.debug("b")
                    debug("c")
                    file.warn("d")
                    list.add(1)
                    list.addAll(list)
                    Audit.record()
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("n + 1", "requirePositive(n)", "debug(\"c\")", "file.warn(\"d\")", "list.addAll(list)", "Audit.record()"),
            manifest.map { it.text("original") },
        )
    }
}
