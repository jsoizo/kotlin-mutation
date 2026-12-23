package sample

fun gateNumbers(gates: Int): List<Int> = (1..gates).toList()

fun rowNumbers(rows: Int): List<Int> {
    val numbers = mutableListOf<Int>()
    for (row in 0 until rows) numbers += row
    return numbers
}

fun isQuietHour(hour: Int): Boolean = hour in 0..<6

fun isOversized(length: Int): Boolean = length !in 1..158

fun seatsBeforeAisle(seats: List<String>): Int {
    var count = 0
    for (seat in seats) {
        if (seat == "aisle") break
        count++
    }
    return count
}

fun openStops(stops: List<String?>): List<String> {
    val open = mutableListOf<String>()
    for (stop in stops) {
        open += stop ?: continue
    }
    return open
}

fun firstDelay(delays: List<Int>): Int {
    var first = 0
    for (delay in delays) {
        if (delay == 0) continue
        first = delay
        break
    }
    return first
}
