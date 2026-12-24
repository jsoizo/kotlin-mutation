// operators: elvis
fun elvis(a: Int?) = a ?: 1
fun early(a: Int?): Int { val b = a ?: return -1; return b }
fun failing(a: Int?): Int = a ?: throw IllegalStateException("?:")
fun commented(a: Int?, b: Int) = (a /* ?: */) /* ?: */ ?: /* b */ (b + 1) // end
fun chained(a: Int?, b: Int?) = a ?: b ?: 0
fun increment(a: Int?, b: Int): Int { var c = b; return a ?: c++ }
fun static(a: String?) = a ?: System.getProperty(a ?: "b")
fun usesTheLeftSide(x: String?) = x ?: listOf(x)

fun main() {
    println("elvis " + elvis(null) + elvis(2))
    println("early " + early(2))
    println("commented " + commented(2, 3))
    println("chained " + chained(1, 2) + chained(null, 2))
    println("increment " + increment(1, 5))
    println("static " + static("a") + static(null))
    println("usesTheLeftSide " + usesTheLeftSide("a"))
    println("failing " + failing(2))
}
