package sample

fun boardingLane(hasPriority: Boolean): String = if (hasPriority) "fast" else "regular"

fun canBoard(hasTicket: Boolean, hasPassport: Boolean): Boolean = hasTicket && hasPassport

fun isRoundTrip(origin: String, destination: String): Boolean = origin == destination

fun gateLabel(gate: String?): String = if (gate == null) "To be announced" else "Gate " + gate.uppercase()
