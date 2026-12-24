// operators: condition, logical-operand, negation
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.*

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
fun lambdas(a: Int, b: Int, c: Int) = listOf(b, c, 0).let { values ->
    if (values.any { it > 1 || it == a } && values.none { it < 0 }) values.count { it != 2 } else -1
}
fun expression(a: Int): String = "is " + (if (a > 1 && (if (a < 5) a != 3 else a in 7..8)) "yes" else "no")
fun sideEffects(a: Int, b: Int, c: Int): String {
    val values = mutableListOf(b, c, a)
    val both = a < 1 && values.removeAt(0) <= values.removeAt(0)
    return values.toString() + both
}
inline fun inlined(a: Int, check: (Int) -> Boolean) = when { a > 1 && check(a) -> 1; !check(a) -> 2; else -> 3 }
class Initialized(a: Int) {
    val flag: Boolean = a > 1 || a == 0
    val text: String
    init { text = if (flag && a <= 1) "small" else "large" }
}
fun fromTry(a: Int) = if (try { 2 / a > 1 } catch (e: ArithmeticException) { a !is Int }) "yes" else "no"
fun early(a: Int, b: Int): Int {
    var last = -1
    for (i in 0..3) {
        if (i == a || i > b) continue
        last = i
        if (i < a || !(i <= b - 1)) return i * 10 else if (i == 2) break
    }
    return last
}

fun main() {
    for (a in -1..2) for (b in -1..2) for (c in -1..2) println(
        listOf(
            runSuspending(a * 5, b + 4), nested(a, b, c), lambdas(a, b, c), expression(a + b * 2 + 4), sideEffects(a, b, c),
            inlined(a) { it <= b }, Initialized(a).run { flag to text }, fromTry(a), early(a, b + 1),
        ),
    )
}
