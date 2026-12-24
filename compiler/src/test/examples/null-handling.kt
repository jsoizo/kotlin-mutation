// operators: boundary, elvis, safe-call, safe-cast
import java.io.File
import kotlin.coroutines.*

class Node(var value: Int, val next: Node?) {
    fun fail(): Nothing = throw IllegalStateException()
    override fun toString() = "node" + value
}
@JvmInline value class Meters(val value: Int)
@JvmInline value class Name(val value: String)

fun valueOf(a: Node) = a.value
fun notNull(a: Node?) = valueOf(a?.next!!)
fun notNullThenElvis(a: Node?) = a?.next!!.next ?: a
fun nullableReceiver(a: Node?) = a?.next.toString()
fun elvisThenSafeCall(a: Node?, b: Node?) = (a ?: b)?.value
fun rightOfElvis(a: Node?, b: Node?) = a ?: b?.next
fun insideLambda(a: Node?) = a?.let { it.next?.value } ?: 0
fun variable(a: Node?): Int { val b: Node? = a?.next; return b?.value ?: 0 }

fun smartCast(a: Node?): Int { val p: Node = a ?: return -1; return p.value }
fun receiverSmartCast(a: Node?): Int { a?.value ?: return -1; return a.value }
fun failing(a: Node?) = try { valueOf(a ?: throw IllegalStateException()) } catch (e: IllegalStateException) { -1 }
fun nothing(a: Node?) = try { a?.fail() } catch (e: IllegalStateException) { "failed" }
fun assigned(a: Node?): Int { a?.value += 5; return a!!.value }
tailrec fun last(a: Node): Node = last(a.next ?: return a)

val waiting = ArrayDeque<() -> Unit>()
suspend fun Node.load(): Int = suspendCoroutine { waiting += { it.resume(value) } }
fun suspending(block: suspend () -> Any?): Any? {
    var result: Any? = "unfinished"
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it.getOrThrow() })
    while (waiting.isNotEmpty()) waiting.removeFirst()()
    return result
}

class Item(val price: Int?, val note: Any)
fun isCheap(a: Item?, limit: Int?) = (a?.price ?: 100) < (limit ?: 10)
fun noteLength(a: Item?) = (a?.note as? String)?.let { if (it.length > 3) it.length else null } ?: 0
fun note(a: Item?) = a?.note as? String

fun main() {
    val node = Node(1, Node(2, Node(3, null)))
    println("notNull " + runCatching { notNull(node) }.getOrElse { it::class.simpleName })
    println("notNullThenElvis " + runCatching { notNullThenElvis(node) }.getOrElse { it::class.simpleName })
    println("nullableReceiver " + nullableReceiver(node))
    println("elvisThenSafeCall " + elvisThenSafeCall(node, node.next))
    println("rightOfElvis " + rightOfElvis(node, node.next) + rightOfElvis(null, node))
    println("insideLambda " + insideLambda(node))
    println("variable " + variable(node))
    println("smartCast " + smartCast(node))
    println("receiverSmartCast " + receiverSmartCast(node))
    println("failing " + failing(node))
    println("nothing " + nothing(node))
    println("assigned " + assigned(Node(1, null)))
    println("tailrec " + last(node))

    val number: Any = 7
    val meters: Meters? = Meters(3)
    val name: Name? = Name("name")
    val primitive: Int? = 4
    println("platformCall " + File("a/b").parent?.length)
    println("platformElvis " + (File("a/b").parent ?: "none"))
    println("primitive " + (primitive ?: 0))
    println("primitiveCall " + primitive?.plus(1))
    println("primitiveCast " + (number as? Int))
    println("valueClass " + (meters ?: Meters(0)))
    println("valueClassCall " + meters?.value)
    println("valueClassCast " + (Meters(3) as Any as? Meters))
    println("nullableValueClass " + (name ?: Name("none")))
    println("suspend " + suspending { node?.load() })
    println("suspendElvis " + suspending { node.next?.load() ?: Node(9, null).load() })
    println("suspendCast " + suspending { node.load() as Int? ?: Node(9, null).load() })

    val item = Item(10, "note")
    println("cheap " + isCheap(item, 20))
    println("limit " + isCheap(item, 10))
    println("length " + noteLength(item) + noteLength(Item(10, "abc")))
    println("note " + note(item))
}
