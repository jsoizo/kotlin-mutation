// operators: arithmetic
val evaluated = mutableListOf<String>()
fun <T> seen(name: String, value: T): T { evaluated += name; return value }
fun mixed(a: Int, b: Long): Long = seen("a", a) + seen("b", b)
fun small(a: Byte, b: Short) = a - b
fun negated(a: Byte) = -seen("c", a)
fun chain(a: Int) = a * 2 - -(a + 1)
fun commented(a: Int, b: Int) = a /* + */ + (b)

fun main() {
    println("mixed " + mixed(7, 2L))
    println("small " + small(7, 2))
    println("times " + 1.5 * seen("d", 2))
    println("div " + seen("e", 7) / 2)
    println("rem " + seen("f", 7) % 2)
    println("negated " + negated(3))
    println("chain " + chain(3))
    println("commented " + commented(1, 2))
    println("evaluated " + evaluated)
}
