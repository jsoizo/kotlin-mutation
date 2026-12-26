package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class LoopJumpMutationTest {
    @TempDir
    lateinit var directory: File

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
    fun skipsContinueOnlyIfTheRestOfTheBodyCanCheckTheValue() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                import kotlin.contracts.*
                class Box(val item: String?)
                @OptIn(ExperimentalContracts::class)
                fun present(s: String?) { contract { returns() implies (s != null) }; if (s == null) error("") }
                fun show(s: String?) = println(s)
                fun read(s: String?, b: Box, seen: MutableList<String?>, next: () -> Boolean): Int {
                    a@ while (true) { if (next()) continue@a; println(s); show(b.item); seen.add(s); print("${'$'}s" + b.item); break }
                    if (s == null || b.item == null) return 0
                    return s.length + b.item.length
                }
                fun standardContract(s: String?, next: () -> Boolean): Int {
                    b@ while (true) { if (next()) continue@b; requireNotNull(s); break }
                    return s.length
                }
                fun ownContract(b: Box, next: () -> Boolean): Int {
                    c@ while (true) { if (next()) continue@c; present(b.item); break }
                    return b.item.length
                }
                fun notNullAssertion(s: String?, next: () -> Boolean): Int {
                    d@ while (true) { if (next()) continue@d; println(s!!); break }
                    return s.length
                }
                fun cast(o: Any, next: () -> Boolean): Int {
                    e@ while (true) { if (next()) continue@e; println(o as String); break }
                    return o.length
                }
                fun fallback(s: String?, next: () -> Boolean): Int {
                    f@ while (true) { if (next()) continue@f; println(s ?: return 0); break }
                    return s.length
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("continue@a" to "break@a"), manifest.changes().filter { (original) -> original != "break" })
    }

    @Test
    fun skipsContinueIfAValOrAGetterChecksTheValue() {
        val manifest = compile(
            directory,
            operators = listOf("loop-jump"),
            jvm = """
                import kotlin.contracts.*
                @OptIn(ExperimentalContracts::class)
                val String?.present: Boolean get() { contract { returns(true) implies (this@present != null) }; return this != null }
                @OptIn(ExperimentalContracts::class)
                val String?.size: Int get() { contract { returns() implies (this@size != null) }; return this!!.length }
                fun getter(s: String?, next: () -> Boolean): Int {
                    a@ while (true) { if (next()) continue@a; if (!s.present) return 0; break }
                    return s.length
                }
                fun printedGetter(s: String?, next: () -> Boolean): Int {
                    b@ while (true) { if (next()) continue@b; println("${'$'}{s.size}"); break }
                    return s.length
                }
                fun storedCheck(s: String?, next: () -> Boolean): Int {
                    val ok = s != null
                    c@ while (true) { if (next()) continue@c; println(s); if (!ok) return 0; break }
                    return s.length
                }
                fun storedSafeCall(s: String?, next: () -> Boolean): Int {
                    val size = s?.length
                    d@ while (true) { if (next()) continue@d; println(s); if (size == null) return 0; break }
                    return s.length
                }
                fun checkedCopy(s: String?, next: () -> Boolean): Int {
                    val t = s
                    e@ while (true) { if (next()) continue@e; println(s); requireNotNull(t); break }
                    return s.length
                }
                fun checkedOriginal(s: String?, next: () -> Boolean): Int {
                    val t = s
                    f@ while (true) { if (next()) continue@f; println(t); requireNotNull(s); break }
                    return t.length
                }
                class Box(val item: String?)
                fun checkedVariable(next: () -> Boolean): Int {
                    var s: String? = "a"
                    if (next()) s = null
                    val t = s
                    i@ while (true) { if (next()) continue@i; if (s == null) return 0; break }
                    return t.length
                }
                fun checkedPropertyOfVariable(first: Box, next: () -> Boolean): Int {
                    var b = first
                    if (next()) b = Box(null)
                    val c = b
                    j@ while (true) { if (next()) continue@j; if (b.item == null) return 0; break }
                    return c.item.length
                }
                fun checkedProperty(b: Box, next: () -> Boolean): Int {
                    val t = b.item
                    h@ while (true) { if (next()) continue@h; println(t); requireNotNull(b.item); break }
                    return t.length
                }
                fun unrelatedVal(s: String?, next: () -> Boolean): Int {
                    val shown = "a" + s
                    val hash = listOf(s).hashCode()
                    g@ while (true) { if (next()) continue@g; if (shown == "b" || hash == 1) return 0; break }
                    if (s == null) return 0
                    return s.length
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("continue@g" to "break@g"), manifest.changes().filter { (original) -> original != "break" })
    }
}
