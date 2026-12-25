package sample

import kotlin.test.Test
import kotlin.test.assertEquals

class LongPassengerListTest {
    @Test
    fun sortsALongPassengerList() {
        val names = List(100_000) { "Passenger ${99_999 - it}" }
        assertEquals("Passenger 0", boardingOrder(names).first())
    }
}
