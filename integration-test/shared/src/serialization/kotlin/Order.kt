package integration

import kotlinx.serialization.Serializable

@Serializable
data class Order(val quantity: Int) {
    init {
        require(quantity > 0)
    }
}
