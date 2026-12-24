// operators: safe-cast
@JvmInline value class Meters(val value: Int)
fun reference(a: Any) = (a) as? String
fun primitive(a: Any) = a as? Int
fun valueClass(a: Any) = a as? Meters
inline fun <reified T> reified(a: Any) = a as? T
fun argument(a: Any) = listOf(a as? String)

fun main() {
    println("reference " + reference("text") + reference(1))
    println("primitive " + primitive(7) + primitive("text"))
    println("valueClass " + valueClass(Meters(3)))
    println("reified " + reified<String>("text"))
    println("argument " + argument("text"))
}
