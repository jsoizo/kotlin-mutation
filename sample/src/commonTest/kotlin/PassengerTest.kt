package sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PassengerTest {
    @Test
    fun assignedSeatIsShown() {
        assertEquals("12A", seatLabel(Passenger("Ada", "12A")))
    }

    @Test
    fun passengerWithoutARequestGetsTheStandardMeal() {
        assertEquals("standard", mealFor(null))
    }

    @Test
    fun loungeOpensAtTheRequestedHour() {
        assertEquals(9, loungeOpeningHour(9))
    }

    @Test
    fun rowIsTheNumberOfTheSeat() {
        assertEquals(12, seatRow(Passenger("Ada", "12A")))
    }

    @Test
    fun greetsNobodyWithoutAPassenger() {
        assertNull(greeting(null))
    }

    @Test
    fun textIsNotATicketNumber() {
        assertNull(ticketNumber("12A"))
    }
}
