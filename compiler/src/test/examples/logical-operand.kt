// operators: logical-operand
fun both(a: Boolean, b: Boolean) = a && b
fun either(a: Boolean, b: Boolean) = a /* || */ || b
fun nested(a: Boolean, b: Boolean, c: Boolean, d: Boolean) = (a || b) && c && (b || !d)
fun calls(l: List<Int>) = l.any { it > 0 || it < -5 } && (l).contains(0)
fun loop(a: Int, b: Int): Int { var i = 0; while (i < a && i < b) i++; return i }
// The comma of a `when` branch and the `if` of a guard are not logical operators
fun comma(x: Int) = when (x) { 1, 2 -> true; else -> false }
fun guard(x: Any, a: Boolean, b: Boolean) = when (x) { is String if a || b -> 1; else -> 2 }
fun simpleGuard(x: Any, a: Boolean) = when (x) { is String if a -> 1; else -> 2 }

fun main() {
    val values = listOf(true, false)
    for (a in values) for (b in values) {
        println("$a $b: both " + both(a, b) + ", either " + either(a, b) + ", guard " + guard("text", a, b))
        for (c in values) for (d in values) println("$a $b $c $d: nested " + nested(a, b, c, d))
    }
    println("calls " + calls(listOf(1)) + calls(listOf(0)) + calls(listOf(1, 0)) + calls(listOf(-6, 0)))
    println("loop " + loop(3, 2) + loop(2, 3))
    println("comma " + comma(2) + comma(3))
    println("simpleGuard " + simpleGuard("text", true) + simpleGuard("text", false))
}
