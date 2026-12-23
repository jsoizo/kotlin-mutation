package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class LoopJumpMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun recordsRangeAndTextOfTheMutatedJump() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                fun jumps(a: List<Int?>) {
                    `break`@ for (x in a) {
                        val y = x ?: break
                        if (y > 0) continue@`break`
                    }
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 3, 22, 3, 27, "break", "continue", mutatorName = "LoopJump"),
                record(2, 4, 20, 4, 36, "continue@`break`", "break@`break`", mutatorName = "LoopJump"),
            ),
            manifest,
        )
    }

    @Test
    fun switchesJumpsInEveryKindOfLoop() {
        val program = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                fun main() {
                    print("for"); for (i in 0..3) { if (i == 1) continue; print(" ${'$'}i") }; println()
                    var a = 0
                    print("while"); while (a < 4) { a++; if (a == 2) break; print(" ${'$'}a") }; println()
                    var b = 0
                    print("doWhile"); do { b++; if (b == 2) continue; print(" ${'$'}b") } while (b < 4); println()
                    print("labeled"); outer@ for (i in 0..1) for (j in 0..2) { if (j == 1) break@outer; print(" ${'$'}i${'$'}j") }; println()
                    print("when"); for (i in 0..3) print(when (i) { 1 -> continue; else -> " ${'$'}i" }); println()
                    print("elvis"); for (i in listOf(1, null, 3)) print(" " + maxOf(2, i ?: break)); println()
                    print("lambda"); for (i in 0..2) listOf("x", "y").forEach { if (i == 1) continue; print(" ${'$'}i${'$'}it") }; println()
                    print("finally"); for (i in 0..2) try { if (i == 1) break; print(" ${'$'}i") } finally { print(" f") }; println()
                    var c = 0
                    print("onlyBreak"); while (true) { c++; if (c == 2) break; print(" ${'$'}c"); if (c == 4) return println() }; println()
                }
            """.trimIndent(),
        )
        val original = listOf(
            "for 0 2 3", "while 1", "doWhile 1 3 4", "labeled 00", "when 0 2 3", "elvis 2", "lambda 0x 0y 2x 2y", "finally 0 f f",
            "onlyBreak 1",
        )

        assertEquals(
            listOf(
                "continue → break" to listOf("for 0"),
                "break → continue" to listOf("while 1 3 4"),
                "continue → break" to listOf("doWhile 1"),
                "break@outer → continue@outer" to listOf("labeled 00 10"),
                "continue → break" to listOf("when 0"),
                "break → continue" to listOf("elvis 2 3"),
                "continue → break" to listOf("lambda 0x 0y"),
                "break → continue" to listOf("finally 0 f f 2 f"),
                "break → continue" to listOf("onlyBreak 1 3 4"),
            ),
            program.changedLines(original),
        )
    }

    @Test
    fun skipsBreakWhenTheConditionNeedsALaterVariable() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                fun declaredLater(next: () -> Int?) {
                    do { if (next() == 1) break; val line = next() } while (line != null)
                }
                fun assignedLater(next: () -> Int) {
                    var line: Int
                    do { if (next() == 2) break; line = next() } while (line > 0)
                }
                fun smartCast(next: () -> String?) {
                    do { val line = next(); if (line == null) { println(3); break } } while (line.length > 0)
                }
                fun primitiveSmartCast(next: () -> Int?) {
                    do { val line = next(); if (line == null) break } while (line > 0)
                }
                fun declaredEarlier(next: () -> Int) {
                    declared@ do { val line = next(); if (line == 4) break@declared } while (line > 0)
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("break@declared" to "continue@declared"), manifest.changes())
    }

    @Test
    fun skipsContinueWhenTheCodeAfterTheLoopNeedsTheRestOfTheBody() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                fun missingReturn(next: () -> Int): Int {
                    a@ while (true) { val x = next(); if (x == 1) continue@a; return x }
                }
                fun unit(next: () -> Int) {
                    b@ while (true) { val x = next(); if (x == 1) continue@b; return }
                }
                fun uninitialized(next: () -> Int): Int {
                    val x: Int
                    c@ while (true) { if (next() == 1) continue@c; x = next(); break@c }
                    return x
                }
                fun initialized(next: () -> Int): Int {
                    var x = 0
                    d@ while (true) { if (next() == 1) continue@d; x = next(); break@d }
                    return x
                }
                fun smartCast(next: () -> String?): Int {
                    var x: String? = null
                    e@ while (x == null) { if (next() == null) continue@e; x = next() }
                    return x.length
                }
                fun noSmartCast(next: () -> String?) {
                    var x: String? = null
                    f@ while (x == null) { if (next() == null) continue@f; x = next() }
                    println(x == "a")
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "continue@b" to "break@b",
                "break@c" to "continue@c",
                "continue@d" to "break@d",
                "break@d" to "continue@d",
                "continue@f" to "break@f",
            ),
            manifest.changes(),
        )
    }

    @Test
    fun skipsContinueWhenAFunctionAroundTheLambdaNeedsAResult() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                fun later(block: () -> Unit) = block()
                fun inlined(next: () -> Int?): Int { run { a@ while (true) { val x = next() ?: continue@a; return x } } }
                fun inlinedTwice(next: () -> Int?): Int {
                    synchronized(next) { next.apply { b@ while (true) { val x = next() ?: continue@b; return x } } }
                }
                fun inlinedInUnit(next: () -> Int?) { run { c@ while (true) { val x = next() ?: continue@c; return } } }
                fun stored(next: () -> Int?): Int { later { d@ while (true) { val x = next() ?: continue@d; error("") } }; return 1 }
                class Read { constructor(next: () -> Int?) { e@ while (true) { val x = next() ?: continue@e; return } } }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("continue@c" to "break@c", "continue@d" to "break@d", "continue@e" to "break@e"), manifest.changes())
    }

    @Test
    fun skipsOnlySmartCastsThatTheJumpLoses() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                class Box(val item: String?, val size: Int?)
                object Shared { val item: String? = null }
                fun property(b: Box, next: () -> Boolean): Int {
                    a@ while (b.item == null) { if (next()) continue@a; return 1 }
                    return b.item.length
                }
                fun primitiveProperty(b: Box, next: () -> Boolean): Boolean {
                    b@ while (b.size == null) { if (next()) continue@b; return false }
                    return b.size > 1
                }
                fun objectProperty(next: () -> Boolean): Int {
                    c@ while (Shared.item == null) { if (next()) continue@c; return 1 }
                    return Shared.item.length
                }
                fun propertyInCondition(next: () -> Box) {
                    d@ do { val b = next(); if (b.item == null) break@d } while (b.item.length > 1)
                }
                fun propertyInEndlessLoop(b: Box, next: () -> Boolean): Int {
                    e@ while (true) { if (next()) continue@e; if (b.item != null) break }
                    return b.item.length
                }
                fun checkedAfterTheLoop(numbers: List<Int>, o: Any): Int {
                    f@ for (n in numbers) { if (n < 0) continue@f; println(o.hashCode()) }
                    return if (o is String) o.length else 1
                }
                fun checkedBeforeTheLoop(b: Box, next: () -> Boolean): Int {
                    if (b.item == null) return 1
                    g@ while (next()) { if (next()) continue@g; println(b.item) }
                    return b.item.length
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("break" to "continue", "continue@f" to "break@f", "continue@g" to "break@g"),
            manifest.changes(),
        )
    }

    @Test
    fun changesTheSameLinesWhenEveryOperatorIsEnabled() {
        val program = compile(
            directory,
            jvm = """
                fun main() {
                    print("jumps"); for (i in 0 until 5) { if (i < 1) continue; if (i == 3) break; print(" ${'$'}i") }; println()
                    print("operand"); for (i in 0..(if (2 >= 2) 1 else 0)) print(" ${'$'}i"); println()
                }
            """.trimIndent(),
        )
        val original = listOf("jumps 1 2", "operand 0 1")

        assertEquals(original, program.run(mutationId = null).output)
        assertEquals(original, program.run(mutationId = 0).output)
        assertEquals(
            listOf(
                "0 until 5" to original,
                "continue" to listOf("jumps", "operand 0 1"),
                "break" to listOf("jumps 1 2 4", "operand 0 1"),
                "0..(if (2 >= 2) 1 else 0)" to listOf("jumps 1 2", "operand 0"),
            ),
            program.manifest.filter { it.text("mutatorName") in setOf("RangeOperator", "LoopJump") }
                .map { it.text("original") to program.run(it.id).output },
        )
    }
}
