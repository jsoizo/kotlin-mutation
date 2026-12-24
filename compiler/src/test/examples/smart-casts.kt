// operators: condition, logical-operand, negation, boolean-literal, loop-jump
import kotlin.contracts.contract

class Q(val v: String?)
class N(val n: Int?)
class P(val q: N)

fun side(x: String?) = if (x == null) 0 else x.length
fun otherSide(x: String?) = if (x != null) x.length else 0
fun noCast(x: String?) = if (x == null) 0 else x.hashCode()
fun typeSide(x: Any) = if (x is String) x.length else 0
fun notTypeSide(x: Any) = if (x !is String) 0 else x.length
fun safeCallLength(x: String?) = if (x?.length == 3) x.length else 0
fun safeCast(x: Any) = if ((x as? String) != null) x.length else 0
fun stored(x: String?): Int { val ok = x != null; return if (ok) x.length else 0 }
fun bothValues(x: String?, y: String?) = if (x == null) y == null else x == y
fun property(q: Q) = if (q.v != null) q.v.length else 0

fun leaves(x: String?): Int { if (x == null) return 0; return x.length }
fun skips(l: List<String?>): Int { var n = 0; for (s in l) { if (s == null) continue; n += s.length }; return n }
fun assigns(x: String?): Int { var y = x; if (y == null) y = "a"; return y.length }
fun inner(x: String?, a: Boolean): Int { if (a) { if (x == null) return 0 } else return 1; return x.length }
fun twice(x: Any?): Int { if (x == null) return 0; if (x is String) return x.length; return 1 }
fun fromLoop(l: List<String?>): Int { var x: String?; val i = l.iterator(); while (true) { x = i.next(); if (x != null) break }; return x.length }

fun whenNull(x: String?) = when (x) { null -> 0; "a" -> 1; else -> x.length }
fun whenTypes(x: Any?) = when (x) { null -> 0; is String -> x.length; is Int -> x + 1; else -> 1 }
fun whenNotType(x: Any) = when (x) { !is String -> 0; else -> x.length }
fun guarded(x: Any) = when (x) { is String if x.length > 1 -> x.length; else -> 0 }
fun whenVal(x: String?) = when (val y = x) { null -> 0; else -> y.length }

fun and(x: String?) = x != null && x.length > 0
fun or(x: String?) = x == null || x.length > 0
fun andEquals(x: String?) = x != null && x == "k"
fun three(x: Any?) = x != null && x is String && x.length > 0
fun notOr(x: String?, a: Boolean) = !(x == null || a) && x.length > 0

fun required(x: String?): Int { require(x != null); return x.length }
fun requiredNotNull(n: Int?): Int { requireNotNull(n); if (n < 3) return 0; return n + 1 }
fun unboxed(n: Int?): Boolean { if (n == null) return false; return n < 3 }
fun unboxedPath(p: P) = if (p.q.n == null) false else p.q.n < 3
fun unsigned(n: UInt?): Boolean { if (n == null) return false; return n < 3u }

fun nullOrEmpty(x: String?) = if (x.isNullOrEmpty()) 0 else x.length
fun elvisFalse(x: String?) = if (x?.isNotEmpty() ?: false) x.length else 0
fun elvisTrue(x: String?) = if (x?.isEmpty() ?: true) 0 else x.length
fun isFalse(x: String?) = if (x.isNullOrEmpty() == false) x.length else 0
fun isTrue(x: Any) = if (x is String == true) x.length else 0
fun isNotTrue(x: Any) = if (x is String != true) 0 else x.length
fun safeIsTrue(x: String?) = if (x?.isEmpty() == true) x.length else 0

@OptIn(kotlin.contracts.ExperimentalContracts::class) fun Any?.isText(): Boolean { contract { returns(true) implies (this@isText is String) }; return this is String }
fun byContract(x: Any?) = if (x.isText()) x.length else 0
@OptIn(kotlin.contracts.ExperimentalContracts::class) fun nullIfNull(x: String?): String? { contract { returnsNotNull() implies (x != null) }; return if (x == null) null else "ok" }
fun byNotNullResult(x: String?) = if (nullIfNull(x) == null) 0 else x.length
@OptIn(kotlin.contracts.ExperimentalContracts::class) fun holds(b: Boolean): Boolean { contract { returns(true) implies b }; return b }
fun byBoolean(x: String?) = if (holds(x != null)) x.length else 0
@OptIn(kotlin.contracts.ExperimentalContracts::class) class Checker { fun ok(x: String?): Boolean { contract { returns(true) implies (x != null) }; return x != null } }
fun bySafeCall(c: Checker?, x: String?) = if (c?.ok(x) != true) 0 else x.length

fun derived(x: String?): Int { val n = x?.length; if (n == null) return 0; return x.length }
fun sameValue(x: String?, y: String): Int { if (x != y) return 0; return x.length }
fun sealedElse(x: Any): Int { val s = if (x is String) x else return 0; return s.length }
fun printed(x: String?): String { if (x == null) return "none"; return "$x" }
fun printedLater(x: String?): String { if (x == null) return "none"; return "<$x>" }
fun passedToJava(x: String?): String { if (x == null) return "none"; return java.util.Objects.requireNonNull(x) }
fun passedAsText(x: Any?): Int = if (x.isText()) textLength(x) else -2
fun textLength(s: String?): Int = s?.length ?: -1
fun sameEmptiness(x: String?, y: String?): Int { if (x.isNullOrEmpty() == y.isNullOrEmpty()) return 0; if (x == null) return -1; return x.length }
fun passed(x: String?): Int { if (x == null) return 0; return listOf(x).size }
fun nullableUse(x: String?): Boolean { if (x == null) return false; return x.isNullOrEmpty() }
fun toNullable(x: String?): String? { if (x == null) return "none"; return x }
fun printedNumber(n: Int?): String { if (n == null) return "none"; return "$n" }
fun passedNumber(n: Int?): Any? { if (n == null) return "none"; return takesNumber(n) }
fun takesNumber(n: Int?): Int? = n
fun passedUnsigned(n: UInt?): String { if (n == null) return "none"; return "$n" }
fun superType(x: Any): String { if (x !is String) return "other"; return x.toString() }
fun inLambda(x: String?): Int { if (x == null) return 0; return run { x.length } }
fun afterTry(x: String?): Int { try { if (x == null) return 0 } finally { println("finally") }; return x.length }
fun doWhile(l: List<String?>): Int { val i = l.iterator(); var x: String?; do { x = i.next(); if (x == null) continue } while (x == null); return x.length }
fun byStoredResult(x: String?): Int { val r = nullIfNull(x); if (r == null) return 0; return x.length }
fun byResultSubject(x: String?) = when (nullIfNull(x)) { null -> 0; else -> x.length }
fun bySafeCallOnResult(x: String?) = if (nullIfNull(x)?.length != null) x.length else 0
fun comparedNotNull(x: String?): Int { if (x!! == "a") return 0; return x.length }
fun branchResult(x: String?): String? = if (x == null) "none" else x

fun show(name: String, call: () -> Any?) =
    println(name + " " + try { call() } catch (e: Throwable) { e::class.simpleName })

fun main() {
    val texts = listOf(null, "", "a", "k", "abc")
    val values = listOf(null, "", "abc", 1, 2.5)
    val flags = listOf(true, false)
    for (x in texts) {
        val functions = listOf(
            ::side, ::otherSide, ::noCast, ::safeCallLength, ::stored, ::leaves, ::assigns, ::whenNull, ::whenVal, ::and, ::or,
            ::andEquals, ::required, ::nullOrEmpty, ::elvisFalse, ::elvisTrue, ::isFalse, ::safeIsTrue, ::byNotNullResult,
            ::byBoolean, ::derived, ::printed, ::printedLater, ::passedToJava, ::passed, ::nullableUse, ::toNullable,
            ::inLambda, ::afterTry, ::byStoredResult, ::byResultSubject, ::bySafeCallOnResult, ::comparedNotNull, ::branchResult,
        )
        functions.forEachIndexed { index, function -> show("text$index $x") { function(x) } }
        show("property $x") { property(Q(x)) }
        show("sameValue $x") { sameValue(x, "abc") }
        for (a in flags) show("flag $x $a") { listOf(inner(x, a), notOr(x, a)) }
        for (y in texts) show("bothValues $x $y") { listOf(bothValues(x, y), sameEmptiness(x, y)) }
        for (c in listOf(null, Checker())) show("bySafeCall $x ${c == null}") { bySafeCall(c, x) }
    }
    for (x in values) {
        listOf(::twice, ::whenTypes, ::three, ::byContract, ::passedAsText).forEachIndexed { index, function -> show("any$index $x") { function(x) } }
        if (x != null) {
            listOf(::typeSide, ::notTypeSide, ::safeCast, ::whenNotType, ::guarded, ::isTrue, ::isNotTrue, ::sealedElse, ::superType)
                .forEachIndexed { index, function -> show("value$index $x") { function(x) } }
        }
    }
    for (n in listOf(null, 1, 3)) {
        show("numbers $n") { listOf(unboxed(n), unboxedPath(P(N(n))), unsigned(n?.toUInt())) }
        show("nullableNumbers $n") { listOf(printedNumber(n), passedNumber(n), passedUnsigned(n?.toUInt())) }
        show("requiredNotNull $n") { requiredNotNull(n) }
    }
    show("skips") { skips(listOf("a", null, "bc")) }
    show("fromLoop") { fromLoop(listOf(null, "ab")) }
    show("doWhile") { doWhile(listOf(null, "ab")) }
}
