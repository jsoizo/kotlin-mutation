package sample

fun boardingOrder(names: List<String>): List<String> {
    val order = mutableListOf<String>()
    names.forEach { order.add(it) }
    order.sort()
    return order
}

fun hasLoungeAccess(member: Boolean, guest: Boolean = false): Boolean = member || guest

fun seatNumber(row: Int, seat: Int): Int = (row - 1) * 6 + seat

fun delayMinutes(scheduled: Int, actual: Int): Int = actual - scheduled

fun totalWeight(weights: IntArray): Int {
    var total = 0
    for (weight in weights) total += weight
    return total
}

class Gate(var number: Int) {
    fun moveToNext() {
        number++
    }
}

fun hoursBehind(offset: Int): Int = -offset
