package sample

fun isBeforeDeadline(hour: Int): Boolean = hour < 17

fun qualifiesForChildFare(age: Int): Boolean = age < 12

fun fitsCarryOn(weight: Int): Boolean = weight < 10

fun needsCoat(temperature: Int): Boolean = temperature < 15

expect fun isFastConnection(latency: Int): Boolean
