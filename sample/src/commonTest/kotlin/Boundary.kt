package sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Boundary {
    @Test
    fun deadlineHasPassedAtClosingTime() {
        assertFalse(isBeforeDeadline(17))
    }

    @Test
    fun youngChildQualifiesForChildFare() {
        assertTrue(qualifiesForChildFare(6))
    }

    @Test
    fun lightBagFitsCarryOn() {
        assertTrue(fitsCarryOn(5))
    }

    @Test
    fun latencyAtThresholdIsNotFast() {
        assertFalse(isFastConnection(100))
    }

    @Test
    fun countsAvailableSeatsWithinTheList() {
        assertEquals(1, countAvailableSeats(listOf(true, false)))
    }
}
