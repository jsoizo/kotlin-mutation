// operators: increment
class Counter(var count: Int) {
    private var hidden = 1
    init { hidden += 4 }
    fun hidden(): Int { hidden++; return hidden }
}
var evaluated = listOf<String>()
fun <T> seen(name: String, value: T): T { evaluated = evaluated + name; return value }
fun postfix(): String { var i = 5; val old = i++; return "$old,$i" }
fun prefix(): String { var i = 5; val new = --i; return "$new,$i" }
fun statement(): Long { var i = 5L; i++; return i }
fun nullable(counter: Counter?): Int? { counter?.count++; return counter?.count }
fun forms(counter: Counter, array: IntArray): String {
    var i = 0
    i /* ++ */ ++
    (counter).count++
    array[i++]--
    counter.count /* += */ += 2
    return "$i ${counter.count} ${array.toList()}"
}

fun main() {
    println("postfix " + postfix())
    println("prefix " + prefix())
    println("statement " + statement())
    val counter = Counter(5)
    println("property " + seen("p", counter).count++ + "," + counter.count)
    println("nullable " + nullable(counter))
    println("hidden " + counter.hidden())
    val array = intArrayOf(5, 6)
    array[seen("i", 0)]++
    array[seen("j", 1)] += seen("k", 2)
    println("array " + array.toList())
    val list = mutableListOf(5.0)
    list[0] *= 2
    println("list " + list)
    counter.count /= 2
    counter.count -= 1
    println("assigned " + counter.count)
    var captured = 7
    run { captured %= 4 }
    println("captured " + captured)
    println("forms " + runCatching { forms(Counter(5), intArrayOf(5, 6)) }.getOrElse { it::class.simpleName })
    println("evaluated " + evaluated)
}
