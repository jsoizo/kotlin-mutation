package integration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json

class OrderTest {
    // Decoding uses a generated constructor, which contains a copy of the init block
    @Test
    fun checksDecodedValues() {
        assertEquals(1, Json.decodeFromString<Order>("""{"quantity":1}""").quantity)
        assertFailsWith<IllegalArgumentException> { Json.decodeFromString<Order>("""{"quantity":0}""") }
    }
}
