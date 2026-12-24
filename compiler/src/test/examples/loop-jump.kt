// operators: loop-jump
fun escapedLabel(a: List<Int?>): Int {
    var sum = 0
    `break`@ for (x in a) {
        val y = x ?: break
        if (y > 5) continue@`break`
        sum += y
    }
    return sum
}

fun main() {
    println("escapedLabel " + escapedLabel(listOf(1, 6, 2, null, 4)))
    print("for"); for (i in 0..3) { if (i == 1) continue; print(" $i") }; println()
    print("both"); for (i in 0 until 5) { if (i < 1) continue; if (i == 3) break; print(" $i") }; println()
    var a = 0
    print("while"); while (a < 4) { a++; if (a == 2) break; print(" $a") }; println()
    var b = 0
    print("doWhile"); do { b++; if (b == 2) continue; print(" $b") } while (b < 4); println()
    print("labeled"); outer@ for (i in 0..1) for (j in 0..2) { if (j == 1) break@outer; print(" $i$j") }; println()
    print("when"); for (i in 0..3) print(when (i) { 1 -> continue; else -> " $i" }); println()
    print("elvis"); for (i in listOf(1, null, 3)) print(" " + maxOf(2, i ?: break)); println()
    print("lambda"); for (i in 0..2) listOf("x", "y").forEach { if (i == 1) continue; print(" $i$it") }; println()
    print("finally"); for (i in 0..2) try { if (i == 1) break; print(" $i") } finally { print(" f") }; println()
    var c = 0
    print("onlyBreak"); while (true) { c++; if (c == 2) break; print(" $c"); if (c == 4) return println() }; println()
}
