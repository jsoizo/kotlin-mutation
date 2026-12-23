package sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BoardingTest {
    @Test
    fun sortedPassengersKeepTheirOrder() {
        assertEquals(listOf("Ada", "Grace"), boardingOrder(listOf("Ada", "Grace")))
    }

    @Test
    fun passengerWithoutMembershipHasNoLoungeAccess() {
        assertFalse(hasLoungeAccess(member = false))
    }

    @Test
    fun numbersSeatsAcrossRows() {
        assertEquals(9, seatNumber(row = 2, seat = 3))
    }

    @Test
    fun flightScheduledAtMidnightIsLate() {
        assertEquals(5, delayMinutes(scheduled = 0, actual = 5))
    }

    @Test
    fun addsUpTheWeightOfEveryBag() {
        assertEquals(15, totalWeight(intArrayOf(7, 8)))
    }

    @Test
    fun gateMovesToTheNextNumber() {
        assertEquals(5, Gate(4).apply { moveToNext() }.number)
    }
}
