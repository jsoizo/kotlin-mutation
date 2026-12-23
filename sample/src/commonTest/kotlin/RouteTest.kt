package sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteTest {
    @Test
    fun numbersEveryGate() {
        assertEquals(listOf(1, 2, 3), gateNumbers(3))
    }

    @Test
    fun numbersRowsFromZero() {
        assertEquals(listOf(0, 1), rowNumbers(2))
    }

    @Test
    fun midnightIsQuiet() {
        assertTrue(isQuietHour(0))
    }

    @Test
    fun countsSeatsBeforeTheAisle() {
        assertEquals(2, seatsBeforeAisle(listOf("A", "B", "aisle", "C")))
    }

    @Test
    fun skipsClosedStops() {
        assertEquals(listOf("North", "South"), openStops(listOf("North", null, "South")))
    }

    @Test
    fun findsTheOnlyDelay() {
        assertEquals(5, firstDelay(listOf(5)))
    }
}
