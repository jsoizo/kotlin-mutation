package sample

import kotlin.test.Test
import kotlin.test.assertFalse

class CarryOnTest {
    @Test
    fun bagOverWeightLimitDoesNotFit() {
        assertFalse(fitsCarryOn(11))
    }
}
