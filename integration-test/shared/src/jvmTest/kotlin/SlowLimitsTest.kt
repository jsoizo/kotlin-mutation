package integration

import kotlin.test.Test
import kotlin.test.assertTrue

class SlowLimitsTest {
    @Test
    fun coversChildAgeSlowly() {
        if (System.getProperty("integration.scenario") == "slow-tests") Thread.sleep(10_000)
        assertTrue(isChild(7))
    }
}
