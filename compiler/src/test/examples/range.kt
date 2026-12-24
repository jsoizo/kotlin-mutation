// operators: range
import kotlin.ranges.until as untilEnd
import kotlin.ranges.until

val evaluated = mutableListOf<String>()
fun <T> seen(name: String, value: T): T { evaluated += name; return value }

fun closed(a: Int, b: Int) = (a)..(b)
fun open(a: Int, b: Int) = a /* .. */ ..< b
fun infix(until: Int, b: Int) = (until) until b
fun long(a: Long, b: Long) = a..b
fun mixedTypes(a: Int, b: Long) = a until b
fun byte(a: Byte, b: Byte) = a..<b
fun char(a: Char, b: Char) = a..b
fun uInt(a: UInt, b: UInt) = a until b
fun uLong(a: ULong, b: ULong) = a..<b
class Page(val number: Int) {
    operator fun rangeTo(last: Page) = number..last.number
    operator fun rangeUntil(end: Page) = number..<end.number
}
fun shift(a: Int, b: Int) = a shl 1 until b
fun alias(a: Int, b: Int) = a untilEnd b
fun escaped(a: Int, b: Int) = a `until` b

fun main() {
    println("int " + closed(1, 2).toList() + open(1, 2).toList() + infix(1, 2).toList())
    println("long " + long(1, 2).toList() + mixedTypes(1, 2).toList())
    println("byte " + byte(1, 2).toList())
    println("char " + char('a', 'b').toList())
    println("unsigned " + uInt(1u, 2u).toList() + uLong(1u, 2u).toList())
    println("userDefined " + (Page(1)..Page(2)).toList() + (Page(1)..<Page(2)).toList())
    println("infix " + shift(1, 3).toList() + alias(1, 2).toList() + escaped(1, 2).toList())
    print("for"); for (i in seen("a", 0)..seen("b", 2)) print(" $i"); println()
    print("step"); for (i in seen("c", 0) until seen("d", 4) step seen("e", 2)) print(" $i"); println()
    print("reversed"); for (i in (seen("f", 0)..<seen("g", 2)).reversed()) print(" $i"); println()
    print("nested"); for (i in 1 downTo 0) for (j in 0..i) print(" $j"); println()
    print("empty"); for (i in 3 until seen("h", 3)) print(" $i"); println()
    print("maximum"); for (i in Int.MAX_VALUE - 1..Int.MAX_VALUE) print(" $i"); println()
    print("minimum"); for (i in Int.MIN_VALUE until Int.MIN_VALUE) print(" $i"); println()
    print("maximumUnsigned"); for (i in UInt.MAX_VALUE - 1u..UInt.MAX_VALUE) print(" $i"); println()
    print("condition"); for (i in 0..(if (2 >= 2) 1 else 0)) print(" $i"); println()
    println("in " + (seen("k", 3) in seen("i", 0)..seen("j", 3L)))
    println("notIn " + (seen("n", 'c') !in seen("l", 'a')..<seen("m", 'c')))
    val stored = seen("o", 1)..seen("p", 3)
    println("stored " + stored.sum())
    println("evaluated " + evaluated)
}
