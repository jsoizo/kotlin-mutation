package sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConditionsTest {
    @Test
    fun priorityPassengerUsesTheFastLane() {
        assertEquals("fast", boardingLane(hasPriority = true))
    }

    @Test
    fun passengerWithTicketAndPassportCanBoard() {
        assertTrue(canBoard(hasTicket = true, hasPassport = true))
    }

    @Test
    fun tripToAnotherAirportIsNotARoundTrip() {
        assertFalse(isRoundTrip("HND", "ITM"))
    }

    @Test
    fun showsTheAssignedGate() {
        assertEquals("Gate A1", gateLabel("a1"))
    }
}
