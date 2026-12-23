package sample

class Passenger(val name: String, val seat: String?)

fun seatLabel(passenger: Passenger): String = passenger.seat ?: "unassigned"

fun mealFor(request: String?): String = request ?: "standard"

fun loungeOpeningHour(requested: Int?): Int = requested ?: 9

fun seatRow(passenger: Passenger?): Int = passenger?.seat?.dropLast(1)?.toInt() ?: 0

fun greeting(passenger: Passenger?): String? = passenger?.name?.uppercase()

fun ticketNumber(scanned: Any): Int? = scanned as? Int
