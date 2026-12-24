// operators: condition
fun withElse(a: Boolean) = if (a) 1 else 2
fun withoutElse(b: Int): Int { var result = 0; if ((b == 1)) result = 1; return result }
fun chain(c: Boolean, d: Boolean) = if (c) 1 else if (d) 2 else 3
fun openChain(e: Boolean, f: List<Int>): Int { var result = 0; if (e) result = 1 else if (f.isEmpty()) result = 2; return result }
fun constants() = listOf(if (true) 1 else 2, if (false) 1 else 2)

fun whenWithElse(a: Boolean, b: Boolean) = when { a -> 1; b -> 2; else -> 3 }
fun whenWithoutElse(c: Boolean, n: Any): Int {
    var result = 0
    when { c -> result = 1 }
    when (n) { 5 -> result += 2 }
    return result
}
fun subject(x: Any, l: List<Any>, m: List<Any>) = when (x) {
    1, 2, /* 0, */ 3 -> 1
    in l, !in m -> 2
    is String if x.length > 1 && l.isEmpty() -> 3
    !is Int -> 4
    else -> 5
}
fun commaWithWrittenOr(p: Boolean, q: Boolean) = when (true) { (p || q), !p -> 1; else -> 2 }
sealed interface Shape { object Dot : Shape; class Box(val size: Int) : Shape }
fun sealedWithElse(s: Shape) = when (s) { is Shape.Dot -> 0; else -> 1 }

// The compiler calls functions with these names in an exhaustive `when` without `else`
fun noWhenBranchMatchedException() = 0
fun throwNoWhenBranchMatchedException() = 0
fun userFallback(a: Boolean) = when { a -> 1; else -> noWhenBranchMatchedException() }
fun userFallbackOfSubject(a: Boolean) = when (a) { true -> 1; else -> throwNoWhenBranchMatchedException() }

fun main() {
    println("withElse " + withElse(true) + withElse(false))
    println("withoutElse " + withoutElse(1) + withoutElse(2))
    println("chain " + chain(true, false) + chain(false, true) + chain(false, false))
    println("openChain " + openChain(true, listOf(1)) + openChain(false, listOf()) + openChain(false, listOf(1)))
    println("constants " + constants())
    println("whenWithElse " + whenWithElse(true, false) + whenWithElse(false, true) + whenWithElse(false, false))
    println("whenWithoutElse " + whenWithoutElse(true, 5) + whenWithoutElse(false, 6))
    println("subject " + listOf(1, 3, "in", "out", 1.5, 6).map { subject(it, listOf("in"), listOf(1, 3, "in", 1.5, 6)) })
    println("subjectGuard " + listOf("ab", "a").map { subject(it, listOf(), listOf("ab", "a")) })
    println("commaWithWrittenOr " + commaWithWrittenOr(true, false))
    println("sealedWithElse " + sealedWithElse(Shape.Dot) + sealedWithElse(Shape.Box(1)))
    println("userFallback " + userFallback(true) + userFallbackOfSubject(true))
}
