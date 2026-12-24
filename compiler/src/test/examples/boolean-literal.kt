// operators: boolean-literal
fun argument(quoted: Boolean = false) = quoted
fun boxed(): Any = true
fun branch(c: Boolean) = if (c) false else true
fun matched(c: Boolean?) = when (c) { true, null -> 1; else -> 2 }
fun and(value: Boolean) = true && value
fun or(value: Boolean) = false || value
// The compiler calls a function with this name in an exhaustive `when` without `else`
fun noWhenBranchMatchedException() = 2
fun userFallback(value: Boolean) = when (value) { true -> 1; else -> noWhenBranchMatchedException() }

fun main() {
    println("argument " + argument())
    println("boxed " + boxed())
    println("branch " + branch(true) + branch(false))
    println("matched " + listOf(null, false).map { matched(it) })
    println("and " + and(1 < 2))
    println("or " + or(1 > 2))
    println("userFallback " + userFallback(1 < 2))
}
