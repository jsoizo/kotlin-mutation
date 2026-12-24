// operators: safe-call
import java.io.File

class Node(var value: Int, val next: Node?) { fun visit() { value += 10 } }
fun trimmed(a: String?) = (a)?.trim()
fun property(a: Node?) = a?.value
fun unused(a: Node?) { a?.visit() }
fun assign(a: Node?) { a?.value = 3 }
fun addAssign(a: Node?) { a?.value += 3 }
fun increment(a: Node?) { a?.value++ }
fun scope(a: Node?) = a?.let { it.value + 1 }
fun operator(a: List<Int>?) = a?.get(0)
fun static(a: String) = File(a).parentFile?.name
fun qualified() = java.lang.System /* comment */
    .getProperty("file.separator")?.length
fun multiline(a: Node?) = a // ?.
    ?.next

fun main() {
    println("trimmed " + trimmed(" a ") + trimmed(null))
    println("property " + property(Node(1, null)) + property(null))
    val node = Node(1, null)
    println("unused " + node.also(::unused).value)
    println("assign " + node.also(::assign).value)
    println("addAssign " + node.also(::addAssign).value)
    println("increment " + node.also(::increment).value)
    println("scope " + scope(node))
    println("operator " + operator(listOf(5)))
    println("static " + static("a/b"))
    println("qualified " + qualified())
    println("multiline " + (multiline(Node(1, node)) === node))
}
