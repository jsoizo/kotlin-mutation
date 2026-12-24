// operators: copy-argument
data class User(val name: String, val age: Int, val tag: String? = null)
data class Box<T>(val value: T, val size: Int)
class Plain(val name: String) { fun copy(name: String) = Plain(name) }
data class Overloaded(val a: Int) { fun copy(times: Long = 1) = List(times.toInt()) { this } }
data class Point(val x: Int = 1, val y: Int)

fun one(u: User) = u.copy(name = "n")
fun two(u: User, n: String) = u.copy(age = 3, name = n)
fun positional(u: User) = u.copy("p", 4)
fun commented(u: User) = u /* copy(a, */ .copy(
    name = "c", // , (
    age = (5),
    tag = "t",
)
fun safe(u: User?) = u?.copy(tag = "s")
fun nested(u: User) = u.copy(name = u.copy(name = "x", age = 6).toString())
fun generic(b: Box<String>) = b.copy(value = "v", size = 2)
fun implicit(u: User) = with(u) { copy(age = 7) }
fun mixed(u: User) = u.copy("m", age = 8, "x")
fun inBrackets(u: User) = u.copy(("(,)"), (9), tag = listOf("a", "b").joinToString(","))
fun chained(u: User) = u.copy(name = "1").copy(age = 2)
fun variable(u: User): User { var v = u; v = v.copy(name = "v", age = v.age + 1); return v }
fun reference(p: Point) = p.copy(x = p.y, y = p.x)
fun overloaded(o: Overloaded) = o.copy(times = 2L).size
fun library(p: Pair<Int, String>) = p.copy(second = "s")
fun plain(p: Plain) = p.copy(name = "q").name

fun main() {
    val user = User("a", 1)
    println("one " + one(user))
    println("two " + two(user, "b"))
    println("positional " + positional(user))
    println("commented " + commented(user))
    println("safe " + safe(user))
    println("nested " + nested(user))
    println("generic " + generic(Box("w", 1)))
    println("implicit " + implicit(user))
    println("plain " + plain(Plain("a")))
    println("mixed " + mixed(user))
    println("inBrackets " + inBrackets(user))
    println("chained " + chained(user))
    println("variable " + variable(user))
    println("reference " + reference(Point(3, 4)))
    println("overloaded " + overloaded(Overloaded(1)))
    println("library " + library(1 to "a"))
}
