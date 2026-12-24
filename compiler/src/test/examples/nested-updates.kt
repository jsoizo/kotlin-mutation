// operators: boundary, logical-operand, call-removal, boolean-literal, arithmetic, increment
// `condition` is left out because the condition below changes a price, also when it is replaced
class Cart(val prices: IntArray, var visits: Int = 0) {
    fun total(limit: Int, log: MutableList<String>, verbose: Boolean = false): Int {
        var sum = 0
        for (index in prices.indices) {
            sum += prices[index] * 2 - if (prices[index]++ * 2 > limit + 1) visits++ else 0
            if (verbose || sum > 6) log.add("sum " + (sum - 1))
        }
        return sum
    }
}

fun main() {
    for (limit in 5..7) {
        val cart = Cart(intArrayOf(3, 4), visits = 1)
        val log = mutableListOf<String>()
        println("total " + cart.total(limit, log))
        println("cart " + cart.prices.toList() + cart.visits)
        println("log " + log)
    }
    println("verbose " + mutableListOf<String>().also { Cart(intArrayOf(1)).total(6, it, verbose = true) })
}
