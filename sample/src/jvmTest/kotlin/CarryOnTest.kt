package sample

import kotlin.test.Test
import kotlin.test.assertFalse

class CarryOnTest {
    @Test
    fun bagAtWeightLimitDoesNotFit() {
        assertFalse(fitsCarryOn(10))
    }
}
