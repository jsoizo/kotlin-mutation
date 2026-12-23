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

    @Test
    fun boardsEveryPassengerInGroups() {
        assertEquals(3, boardingGroups(25))
    }

    @Test
    fun countsStopsUntilTheLastOne() {
        assertEquals(3, totalStopsUntil(0, 3))
    }

    @Test
    fun suitcaseAtWeightLimitHasNoFee() {
        assertFalse(needsHeavyBagFee(Suitcase(23)))
    }

    @Test
    fun flightWithFreeSeatsIsNotFullyBooked() {
        assertFalse(isFullyBooked(listOf("Ada", "Grace"), 3))
    }

    @Test
    fun passengersWithTheSameNameBoardTogether() {
        assertFalse(boardsBefore("Ada", "Ada"))
    }
}
