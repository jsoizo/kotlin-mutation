// operators: negation
class Flag { operator fun not() = this }
fun equality(a: Int, b: Int) = listOf(a == b, (a) /* != */ != (b))
fun identity(a: Any?, b: Any?) = listOf(a === b, a !== b, a.hashCode() == b?.hashCode())
fun type(a: Any) = listOf(a is String, (a) !is String)
fun range(a: Int, l: List<Int>) = listOf(a in l, l.size !in 1..a)
fun not(a: Boolean, l: List<Int>) = listOf(!a, !l.isEmpty(), ! (a || l.isEmpty()), !!a, a.not())
// Without the `!`, the first comparison gives the same result as with `!=`, so it has no mutant of its own
fun whole(a: Int, b: Int) = !(a == b) || listOf((a == b).not()).first()
fun loop(l: MutableList<Int>): List<Int> { while (!l.isEmpty()) l.removeAt(0); return l }
fun branchResult(a: Boolean, b: Int) = if (a) b == 1 else b == 2
fun custom(flag: Flag) = !flag
val evaluated = mutableListOf<String>()
fun <T> seen(name: String, value: T): T { evaluated += name; return value }

fun main() {
    println("equality " + equality(1, 1))
    println("identity " + identity("a", "b"))
    println("type " + type("a"))
    println("range " + range(1, listOf(1)))
    println("not " + not(false, listOf(1)))
    println("whole " + whole(1, 1))
    println("loop " + loop(mutableListOf(1)))
    println("branchResult " + branchResult(true, 1) + branchResult(false, 1))
    println("once " + !seen("a", true) + (seen("b", 1) == seen("c", 2)) + evaluated)
    val flag = Flag()
    println("custom " + (custom(flag) === flag))
}
