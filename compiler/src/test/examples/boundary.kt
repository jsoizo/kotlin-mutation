// operators: boundary
import kotlin.math.abs

val evaluated = mutableListOf<String>()
fun <T> seen(name: String, value: T): T { evaluated += name; return value }

class Version(val major: Int)
operator fun Version.compareTo(other: Version) = major.compareTo(other.major)
object Reversed {
    operator fun Version.compareTo(other: Version) = other.major.compareTo(major)
    fun member(v: Version, w: Version) = v > w
}
fun property(v: Version) = v.major < 3
fun callResult(v: Version, limit: Int) = abs(v.major) <= limit
fun mixedTypes(a: Int, b: Long) = a + 1 > b
fun floating(a: Double) = a >= 0.5
fun string(a: String, b: String) = a < b
fun unsigned(a: UInt, b: UInt) = a <= b
fun extension(v: Version, w: Version) = v > w
fun <T : Comparable<T>> generic(a: T, b: T) = a >= b
fun explicit(a: String, b: String) = a.compareTo(b) < 0
fun typeArguments(s: String) = s.map<Int> { it.code }.size > 1
fun safeCall(s: String?, limit: Int) = (s?.length ?: 0) <= (limit)
fun smartCast(a: Any, b: Int?) = a is Int && b != null && a >= b
// `getInteger` returns a Java Integer. If it is null, reading it fails before the right side is evaluated
fun unboxed(a: Int?) = try { Integer.getInteger("missing", a) < seen("unboxed", 3) } catch (e: NullPointerException) { "null" }

fun commented(a: Int, b: Int) = (a) /* < /* < */ */ < (b)
fun multiline(a: Int, b: Int) = (a // <
    <
    b)
fun atLeast(a: Int, b: Int) = a /* > <= */ >= b
fun above(a: Int, b: Int) = (a // >=
    > /* < */ b)

fun nested(a: Int, b: Int, c: Int) = (a < b) >= (b > c)
fun argument(a: List<Int>, b: Int) = a.count { it <= b } < b
fun loopVariable(limit: Int): Boolean {
    for (i in 10..11) if (i < limit) return true
    return false
}
fun destructuredLoop(pairs: List<Pair<Int, Int>>, limit: Int): Boolean {
    for ((x, _) in pairs) if (x > limit) return true
    return false
}
fun destructuredLambda(limit: Int) = listOf(10 to 0).any { (x, _) -> x <= limit }

val initialized = seen("a", 1) < seen("b", 1)
fun defaulted(c: Int, result: Boolean = c <= seen("c", 3)) = result
open class Base(val fromSuper: Boolean)
class Derived(d: Int) : Base(d > seen("d", 4)) {
    val fromInit: Boolean
    init { fromInit = d >= seen("e", 4) }
}
enum class Entry(val flag: Boolean) { ONLY(seen("f", 5) < 5) }
inline fun inlined(g: Int, limit: () -> Int) = g < limit()
val delegated by lazy { seen("h", 7) <= 7 }

fun main() {
    println("member " + Reversed.member(Version(1), Version(1)))
    println("property " + property(Version(3)))
    println("callResult " + callResult(Version(-2), 2))
    println("mixedTypes " + mixedTypes(1, 2L))
    println("floating " + floating(0.5))
    println("string " + string("a", "a"))
    println("unsigned " + unsigned(4_000_000_000u, 4_000_000_000u))
    println("extension " + extension(Version(1), Version(1)))
    println("generic " + generic("a", "a"))
    println("explicit " + explicit("a", "a"))
    println("typeArguments " + typeArguments("a"))
    println("safeCall " + safeCall(null, 0))
    println("smartCast " + smartCast(1, 1))
    println("unboxed " + unboxed(null) + " " + unboxed(3))
    println("comments " + commented(1, 1) + multiline(1, 1) + atLeast(1, 1) + above(1, 1))
    println("nested " + nested(1, 1, 1) + nested(1, 1, 0))
    println("argument " + argument(listOf(1, 2), 2))
    println("loopVariable " + loopVariable(10))
    println("destructuredLoop " + destructuredLoop(listOf(10 to 0), 10))
    println("destructuredLambda " + destructuredLambda(10))
    println("initializer " + initialized)
    println("default " + defaulted(3))
    val derived = Derived(4)
    println("super " + derived.fromSuper)
    println("init " + derived.fromInit)
    println("enum " + Entry.ONLY.flag)
    println("inline " + inlined(6) { seen("g", 6) })
    println("delegate " + delegated)
    println("lambda " + listOf(8).map { it > seen("i", 8) })
    println("evaluatedString " + (seen("j", "x") >= seen("k", "x")))
    println("evaluatedNested " + (false < (seen("l", 1) < seen("m", 1))))
    println("evaluated " + evaluated)
}
