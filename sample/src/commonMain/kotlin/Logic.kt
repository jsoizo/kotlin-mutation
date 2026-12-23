package sample

fun isBeforeDeadline(hour: Int): Boolean = hour < 17

fun qualifiesForChildFare(age: Int): Boolean = age < 12

fun fitsCarryOn(weight: Int): Boolean = weight < 10

fun needsCoat(temperature: Int): Boolean = temperature < 15

expect fun isFastConnection(latency: Int): Boolean

fun countAvailableSeats(occupiedSeats: List<Boolean>): Int {
    val limit = occupiedSeats.size
    var index = 0
    var available = 0
    while (index < limit) {
        if (!occupiedSeats[index]) available++
        index++
    }
    return available
}

fun boardingGroups(passengers: Int): Int {
    var groups = 0
    var boarded = 0
    while (boarded < passengers) {
        boarded = (boarded + 10).coerceIn(0, passengers)
        groups++
    }
    return groups
}

fun totalStopsUntil(stop: Int, lastStop: Int): Int =
    if (stop < lastStop) 1 + totalStopsUntil(minOf(stop + 1, lastStop), lastStop) else 0

class Suitcase(val weight: Int)

fun needsHeavyBagFee(suitcase: Suitcase): Boolean = suitcase.weight > 23

fun isFullyBooked(passengers: List<String>, seats: Int): Boolean = passengers.count() >= seats

fun boardsBefore(name: String, other: String): Boolean = name < other
