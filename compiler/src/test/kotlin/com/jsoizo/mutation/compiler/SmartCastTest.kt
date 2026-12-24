package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class SmartCastTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun keepsTheSideOfAnIfThatDoesNotNeedTheCheck() {
        assertChanges(
            "condition",
            "fun f(x: String?) = if (x == null) 0 else x.length" to listOf("x == null" to "true"),
            "fun f(x: String?) = if (x != null) x.length else 0" to listOf("x != null" to "false"),
            "fun f(x: String?) = if (x == null) 0 else x.hashCode()" to listOf("x == null" to "true"),
            "fun f(x: String?) = if (x == null) 0 else 1" to listOf("x == null" to "false", "x == null" to "true"),
            "fun f(x: Any) = if (x is String) x.length else 0" to listOf("x is String" to "false"),
            "fun f(x: Any) = if (x !is String) 0 else x.length" to listOf("x !is String" to "true"),
            "fun f(x: Int?) = if (x == null) false else x > 1" to listOf("x == null" to "true"),
            "fun f(x: String?) = if (x.isNullOrEmpty()) 0 else x.length" to listOf("x.isNullOrEmpty()" to "true"),
            "fun f(x: String?) = if (x?.length == 3) x.length else 0" to listOf("x?.length == 3" to "false"),
            "fun f(x: Any) = if ((x as? String) != null) x.length else 0" to listOf("(x as? String) != null" to "false"),
            "fun f(x: String?): Int { val ok = x != null; return if (ok) x.length else 0 }" to listOf("ok" to "false"),
            "fun f(x: String?, y: String?) = if (x == null) y == null else x == y" to
                listOf("x == null" to "false", "x == null" to "true"),
            "class Q(val v: String?); fun f(q: Q) = if (q.v != null) q.v.length else 0" to listOf("q.v != null" to "false"),
            "class Q(val v: String?); fun f(q: Q, r: Q) = if (q.v != null) r.v?.length else 0" to
                listOf("q.v != null" to "false", "q.v != null" to "true"),
        )
    }

    @Test
    fun includesTheCodeAfterABranchThatLeavesOrAssigns() {
        assertChanges(
            "condition",
            "fun f(x: String?): Int { if (x == null) return 0; return x.length }" to emptyList(),
            "fun f(x: String?): Int { if (x == null) { println(); return 0 }; return 1 }" to listOf("x == null" to "false"),
            "fun f(x: String?, y: Int): Int { if (y == 1) return 0; return x!!.length }" to listOf("y == 1" to "false"),
            "fun f(l: List<String?>) { for (s in l) { if (s == null) continue; println(s.length) } }" to emptyList(),
            "fun f(x: String?): Int { if (x != null) println() else error(\"\"); return x.length }" to listOf("x != null" to "false"),
            "fun f(x: String?): Int { var y = x; if (y == null) y = \"a\"; return y.length }" to emptyList(),
            "fun f(x: String?): Int { if (x == null) println(); return x!!.length }" to listOf("x == null" to "false"),
            "fun f(l: List<String?>) = l.map { if (it == null) return@map 0; it.length }" to emptyList(),
            "fun f(x: String?, a: Boolean): Int { if (a) { if (x == null) return 0 } else return 1; return x.length }" to
                listOf("a" to "false", "a" to "true"),
            "fun f(x: Any?): Int { if (x == null) return 0; if (x is String) return x.length; return 1 }" to
                listOf("x == null" to "false", "x is String" to "false"),
            "fun f(x: String?, y: Boolean): Int { if (x == null) { while (true) { if (y) return 0 } }; return x.length }" to
                listOf("y" to "false"),
            "fun f(x: String?, y: Boolean): Int { if (x == null) { while (true) { if (y) break } }; return x!!.length }" to
                listOf("x == null" to "false", "y" to "false"),
        )
    }

    @Test
    fun includesTheLaterBranchesOfAWhen() {
        assertChanges(
            "condition",
            "fun f(x: String?) = when (x) { null -> 0; \"a\" -> 1; else -> x.length }" to listOf("\"a\"" to "false"),
            "fun f(x: Any?) = when (x) { null -> 0; is String -> x.length; is Int -> x + 1; else -> 1 }" to
                listOf("null" to "false", "is String" to "false", "is Int" to "false"),
            "fun f(x: Any) = when (x) { !is String -> 0; else -> x.length }" to emptyList(),
            "fun f(x: Any) = when (x) { is String if x.length > 1 -> x.length; else -> 0 }" to
                listOf("is String if x.length > 1" to "false"),
            "fun f(x: String?) = when (val y = x) { null -> 0; else -> y.length }" to emptyList(),
            "fun f(x: String?) = when { x == null -> 0; x.length > 1 -> 1; else -> 2 }" to listOf("x.length > 1" to "false"),
        )
    }

    @Test
    fun keepsOnlyOperandsThatTheRestDoesNotNeed() {
        assertChanges(
            "logical-operand",
            "fun f(x: String?) = x != null && x.length > 0" to listOf("x != null && x.length > 0" to "x != null"),
            "fun f(x: String?) = x == null || x.length > 0" to listOf("x == null || x.length > 0" to "x == null"),
            "fun f(x: Int?) = x != null && x > 0" to listOf("x != null && x > 0" to "x != null"),
            "fun f(x: String?) = x != null && x == \"k\"" to
                listOf("x != null && x == \"k\"" to "x != null", "x != null && x == \"k\"" to "x == \"k\""),
            "fun f(x: String?, a: Boolean) = if (a && x != null) x.length else 0" to listOf("a && x != null" to "x != null"),
            "fun f(x: String?, a: Boolean): Int { if (x == null || a) return 0; return x.length }" to
                listOf("x == null || a" to "x == null"),
            "fun f(x: Any?) = x != null && x is String && x.length > 0" to listOf(
                "x != null && x is String" to "x is String",
                "x != null && x is String && x.length > 0" to "x != null && x is String",
            ),
            "fun f(x: String?, a: Boolean) = !(x == null || a) && x.length > 0" to listOf(
                "!(x == null || a) && x.length > 0" to "!(x == null || a)", "x == null || a" to "x == null",
            ),
        )
    }

    @Test
    fun negatesOnlyChecksThatTheRestDoesNotNeed() {
        assertChanges(
            "negation",
            "fun f(x: String?): Int { require(x != null); return x.length }" to emptyList(),
            "fun f(x: String?): Int { require(x != null); return 1 }" to listOf("x != null" to "x == null"),
            "fun f(x: String?): Int { val ok = x != null; return if (ok) x.length else 0 }" to emptyList(),
            "fun f(x: String?): Int { println(x != null); return if (x != null) x.length else 0 }" to
                listOf("x != null" to "x == null"),
            "fun f(x: String?) { while (x != null) println(x.length) }" to emptyList(),
            "fun f(x: String?) { while (x != null) println() }" to listOf("x != null" to "x == null"),
            "fun f(x: Any) = x is String" to listOf("x is String" to "x !is String"),
        )
    }

    @Test
    fun recognizesNullableValuesReadWithoutAnImplicitCast() {
        assertChanges(
            "condition",
            "fun f(n: Int?): Boolean { if (n == null) return false; return n < 3 }" to emptyList(),
            "fun f(n: Int?): Boolean { if (n == null) return false; return n == 3 }" to listOf("n == null" to "false"),
            "fun f(n: Any): Boolean { if (n !is Int) return false; return n < 3 }" to emptyList(),
            "fun f(n: UInt?): Boolean { if (n == null) return false; return n < 3u }" to emptyList(),
            "fun f(n: Double?): Boolean { if (n == null) return false; return 3.0 >= n }" to emptyList(),
            "class Q(val n: Int?); class P(val q: Q); fun f(p: P) = if (p.q.n == null) false else p.q.n < 3" to
                listOf("p.q.n == null" to "true"),
            "class Q(val n: Int?); class P(val q: Q); fun f(p: P) = if (p.q.n == null) false else p.q.n == 3" to
                listOf("p.q.n == null" to "false", "p.q.n == null" to "true"),
            "fun f(n: Int?) = when (n) { null -> false; else -> n < 3 }" to emptyList(),
            "fun f(n: Int?) = when (n) { null -> false; else -> n == 3 }" to listOf("null" to "false"),
            "class Q(val n: Int?); fun f(q: Q) = when (val n = q.n) { null -> false; else -> n < 3 }" to emptyList(),
        )
        assertChanges(
            "logical-operand",
            "class Q(val n: Int?); fun f(q: Q) = q.n != null && q.n < 3" to listOf("q.n != null && q.n < 3" to "q.n != null"),
            "class Q(val n: Int?); fun f(q: Q) = q.n != null && q.n == 3" to
                listOf("q.n != null && q.n == 3" to "q.n != null", "q.n != null && q.n == 3" to "q.n == 3"),
        )
        assertChanges(
            "negation",
            "fun f(n: Int?): Boolean { require(n != null); return n < 3 }" to emptyList(),
            "fun f(n: Int?): Boolean { require(n != null); return n == 3 }" to
                listOf("n != null" to "n == null", "n == 3" to "n != 3"),
        )
    }

    @Test
    fun recognizesChecksThatDoNotCompareTheValueDirectly() {
        val contract = "@OptIn(kotlin.contracts.ExperimentalContracts::class) fun Any.isR(): Boolean " +
            "{ kotlin.contracts.contract { returns(true) implies (this@isR is R) }; return this is R }"
        assertChanges(
            "condition",
            "class R(val r: Int); $contract; fun f(e: Any) = if (e.isR()) e.r else 0" to listOf("e.isR()" to "false"),
            "fun f(x: String?) = if (x?.isNotEmpty() ?: false) x.length else 0" to
                listOf("x?.isNotEmpty() ?: false" to "false"),
            "fun f(x: String?) = if (x?.isEmpty() ?: true) 0 else x.length" to listOf("x?.isEmpty() ?: true" to "true"),
            "fun f(x: String?) = if (x?.isEmpty() ?: true) 0 else 1" to
                listOf("x?.isEmpty() ?: true" to "false", "x?.isEmpty() ?: true" to "true"),
            "fun f(x: String?) = if (x.isNullOrEmpty() == false) x.length else 0" to
                listOf("x.isNullOrEmpty() == false" to "false"),
            "fun f(x: Any) = if (x is String == true) x.length else 0" to listOf("x is String == true" to "false"),
            "fun f(x: Any) = if (x is String != true) 0 else x.length" to listOf("x is String != true" to "true"),
            "class Q(v: String?) { val w: String? = v; get() = if (field != null) field.length.toString() else null }" to
                listOf("field != null" to "false"),
        )
    }

    @Test
    fun ignoresCallsThatCannotCheckAnArgument() {
        assertChanges(
            "condition",
            "fun f(x: String?, l: List<String?>): Int { if (l.contains(x)) return 0; if (x == null) return 1; return x.length }" to
                listOf("l.contains(x)" to "false"),
            "fun f(x: String?, l: List<String?>): Int { if (x.isNullOrEmpty() || x in l) return 0; return x.length }" to emptyList(),
            "fun f(n: Int?): Int { requireNotNull(n); if (n < 3) return 0; return n + 1 }" to listOf("n < 3" to "false"),
        )
        assertChanges(
            "logical-operand",
            "fun f(n: Int?, m: Int?): Int { if (n == null || m == null || n < m) return 0; return n + m }" to
                listOf("n == null || m == null || n < m" to "n == null || m == null"),
            "fun f(n: Int?, a: Boolean): Int { if (n != null && n < 3 && a) return n + 2; return 0 }" to
                listOf("n != null && n < 3" to "n != null", "n != null && n < 3 && a" to "n != null && n < 3"),
            "fun f(x: String?, a: Boolean): Int { if (a || x.isNullOrEmpty()) return 0; return x.length }" to
                listOf("a || x.isNullOrEmpty()" to "x.isNullOrEmpty()"),
        )
    }

    @Test
    fun protectsSmartCastsFromBooleanContractArguments() {
        val isTrue = "@OptIn(kotlin.contracts.ExperimentalContracts::class) fun isTrue(b: Boolean): Boolean " +
            "{ kotlin.contracts.contract { returns(true) implies b }; return b }"
        val isFalse = "@OptIn(kotlin.contracts.ExperimentalContracts::class) fun isFalse(b: Boolean): Boolean " +
            "{ kotlin.contracts.contract { returns(true) implies (!b) }; return !b }"
        assertChanges(
            "condition",
            "$isTrue; fun f(x: String?, l: List<String?>) = if (l.contains(x) && isTrue(x != null)) x.length else 0" to
                listOf("l.contains(x) && isTrue(x != null)" to "false"),
            "$isFalse; fun f(x: String?) = if (isFalse(x == null)) x.length else 0" to
                listOf("isFalse(x == null)" to "false"),
            "$isTrue; fun f(x: Any?) = if (isTrue(x is String)) x.length else 0" to
                listOf("isTrue(x is String)" to "false"),
        )
    }

    @Test
    fun recognizesContractsOfGettersAndMembers() {
        val import = "kotlin.contracts"
        val returnsTrue = "$import.contract { returns(true) implies"
        val optIn = "@OptIn($import.ExperimentalContracts::class)"
        assertChanges(
            "condition",
            "$optIn val String?.ok: Boolean get() { $returnsTrue (this@ok != null) }; return this != null }; " +
                "fun f(x: String?) = if (x.ok) x.length else 0" to listOf("x.ok" to "false"),
            "open class B { $optIn fun ok(v: Any?): Boolean { $returnsTrue (v is String) }; return v is String } }; class C : B(); " +
                "fun f(x: Any?) = if (C().ok(x)) x.length else 0" to listOf("C().ok(x)" to "false"),
        )
    }

    @Test
    fun flipsOnlyLiteralsThatASmartCastDoesNotDependOn() {
        assertChanges(
            "boolean-literal",
            "fun f(x: String?) = if (x?.isNotEmpty() ?: false) x.length else 0" to emptyList(),
            "fun f(x: String?) = if (x?.isNotEmpty() ?: false) 1 else 0" to listOf("false" to "true"),
            "fun f(x: String?) = if (x.isNullOrEmpty() == false) x.length else 0" to emptyList(),
            "fun f(x: String?) = if (x?.isEmpty() == true) x.length else 0" to listOf("true" to "false"),
            "fun f(x: Any) = if (x is String == true) x.length else 0" to emptyList(),
        )
    }

    @Test
    fun followsAValueOutOfALoopAndThroughAReassignment() {
        assertChanges(
            "condition",
            "fun f(l: List<String?>): Int { var x: String?; var i = 0; " +
                "while (true) { x = l[i]; if (x != null) break else i++ }; return x.length }" to
                listOf("x != null" to "false"),
            "fun f(a: String?, b: String?): Int { var x = a; val y = x; if (y == null) return 0; " +
                "x = b; if (x != null) return y.length + x.length; return 1 }" to listOf("x != null" to "false"),
            "fun f(a: String?): Int { var x = a; x = x?.trim(); return when (x) { null -> 0; else -> x.length } }" to emptyList(),
        )
    }

    @Test
    fun preservesANullCheckBeforeANullableTypeCheck() {
        assertChanges(
            "logical-operand",
            "fun f(x: Any?) = x != null && x is CharSequence? && x.hashCode() > 0" to listOf(
                "x != null && x is CharSequence?" to "x != null",
                "x != null && x is CharSequence? && x.hashCode() > 0" to "x != null && x is CharSequence?",
            ),
        )
    }

    private fun assertChanges(operator: String, vararg cases: Pair<String, List<Pair<String, String>>>) {
        val source = cases.withIndex().joinToString("\n") { (index, case) -> "object Case$index { ${case.first} }" }
        val changesByLine = compile(directory, operators = listOf(operator), jvm = source).manifest
            .groupBy({ it.text("line").toInt() }, { it.text("original") to it.text("replacement") })

        assertEquals(
            cases.joinToString("\n") { (code, changes) -> "$code: $changes" },
            cases.withIndex().joinToString("\n") { (index, case) -> "${case.first}: ${changesByLine[index + 1].orEmpty()}" },
        )
    }
}
