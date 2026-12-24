// operators: call-removal
fun checked(size: Int): String {
    val log = mutableListOf<String>()
    fun next(): Int { val added = log.add("next"); return log.size }
    fun record(value: Int): Boolean = log.add("record" + value)
    require(size > 0) { "size" }
    record(next())
    return log.joinToString()
}
fun branches(add: Boolean): Set<Int> {
    val numbers = mutableSetOf(1)
    if (add) numbers.add(2) else numbers.remove(1)
    return numbers
}
class Resource(val log: MutableList<String>) {
    fun name(): String { val added = log.add("name"); return "name" }
    fun close() { log.clear() }
    fun use(): List<String> {
        try { name() } finally { log += "finally" }
        return log
    }
}
fun closed(): List<String> { val log = mutableListOf("open"); val closed = Resource(log).close(); return log }

open class Base(val log: MutableList<Int>) { open fun start() { log += 10 } }
class Server(log: MutableList<Int>, val callback: () -> Unit) : Base(log) {
    init { log.add(0) }
    override fun start() { super.start(); (callback)(); callback.invoke() }
    fun stop() { log.clear() }
    fun loops() {
        var turns = 0
        while (turns++ < 1) log.clear()
        do log.add(1) while (turns++ < 4)
        for (i in 1..2) log.add(i)
    }
    fun nested(n: Int) {
        when (n) { 1 -> log.add(2); else -> { log.clear() } }
        try { log.add(6 / n) } catch (e: Exception) { log.add(4) }
    }
}
infix fun MutableList<Int>.send(value: Int) { this += value }
fun lambdas(log: MutableList<Int>): Boolean {
    val last = log.let { it.clear(); it.add(5) }
    listOf(1).forEach { log.add(it) }
    log send 2
    return last
}

fun thrown(l: List<Int>): Int { l.forEach { if (it > 1) return it }; throw IllegalStateException() }
fun failed(l: List<Int>): Int { l.forEach { if (it > 2) return it }; error("none") }
fun returned(l: List<Int>): Int { l.forEach { if (it > 3) return it }; if (l.isEmpty()) return 1 else return 2 }
fun caught(l: List<Int>): Int {
    l.forEach { if (it > 4) return it }
    try { return l.first() } catch (e: Exception) { return 2 }
}
fun endless(l: List<Int>): Int { var n = 0; while (true) { l.forEach { if (it > 5) return it }; if (n++ > 3) error("endless") } }
fun beforeEndless(l: List<Int>): Int { l.forEach { if (it > 6) return it }; while (true) { if (l.size > 1) return 1 } }
fun inBranch(l: List<Int>): Int { if (l.size > 1) { l.forEach { if (it > 6) return it }; return 1 } else { return 2 } }

class Score(var value: Int) {
    operator fun plusAssign(other: Int) { value = value + other }
    operator fun minusAssign(other: Int) { value = value - other }
    operator fun timesAssign(other: Int) { value = value * other }
    operator fun divAssign(other: Int) { value = value / other }
    operator fun remAssign(other: Int) { value = value % other }
}
class ScoreArray {
    val scores = List(2) { Score(it) }
    operator fun set(index: Int, value: Int): Boolean { scores[index].value = value; return true }
}
fun operators(score: Score): Int { score += 8; score -= 1; score *= 4; score /= 2; score %= 9; return score.value }
fun indexed(first: Boolean): List<Int> {
    val array = ScoreArray()
    if (first) array[0] = 5 else array[1] = 6
    return array.scores.map { it.value }
}
fun assigned(map: MutableMap<String, MutableList<Int>>): Map<String, List<Int>> {
    map["a"]!! += 2
    (map) += "b" to mutableListOf(3)
    map /* [ */ [
        "c" // ] =
    ] = mutableListOf(4).also { it += 5; it[0] = 6 }
    return map
}

fun main() {
    val log = mutableListOf<Int>()
    val server = Server(log) { log += 20 }
    val lambdaLog = mutableListOf(7)
    val exits = listOf(::thrown, ::failed, ::returned, ::caught, ::endless, ::beforeEndless, ::inBranch)
    val printed = listOf(
        "checked " + checked(1),
        "rejected " + runCatching { checked(0) }.exceptionOrNull()?.message,
        "added " + branches(true),
        "removed " + branches(false),
        "used " + Resource(mutableListOf()).use(),
        "closed " + closed(),
        "init " + log.toList(),
        "start " + server.run { start(); log.toList() },
        "loops " + server.run { loops(); log.toList() },
        "nested " + server.run { nested(1); log.toList() },
        "nestedElse " + server.run { nested(0); log.toList() },
        "stop " + server.run { stop(); log.toList() },
        "lambdas " + lambdas(lambdaLog) + lambdaLog,
        "exits " + exits.map { exit -> runCatching { exit(listOf(0, 7)) }.getOrElse { it::class.simpleName } },
        "operators " + operators(Score(1)),
        "indexedFirst " + indexed(true),
        "indexedSecond " + indexed(false),
        "assigned " + assigned(mutableMapOf("a" to mutableListOf(1))),
    ).forEach(::println)
}
