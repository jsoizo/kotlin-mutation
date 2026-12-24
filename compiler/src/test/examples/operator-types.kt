// operators: arithmetic, increment
import java.math.BigDecimal
import java.time.LocalDate
import java.time.Period
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

val evaluated = mutableListOf<String>()
fun <T> seen(name: String, value: T): T { evaluated.add(name); return value }

open class Money(val cents: Int) {
    open operator fun plus(other: Money) = Money(cents.plus(other.cents))
    open operator fun minus(other: Money) = Money(cents.minus(other.cents))
    operator fun unaryMinus() = Money(cents.unaryMinus())
    operator fun inc() = Money(cents.inc())
    operator fun dec() = Money(cents.dec())
    override fun toString() = "$cents"
}
class Coin(cents: Int) : Money(cents) {
    override fun minus(other: Money) = Money(cents.minus(other.cents).times(10))
}
class Wallet(var money: Money, var stamps: List<String>)

@JvmInline value class Meters(val value: Int) {
    operator fun plus(other: Meters) = Meters(value.plus(other.value))
    operator fun minus(other: Meters) = Meters(value.minus(other.value))
}

@JvmInline value class Bag<T>(private val items: List<T>) {
    operator fun plus(other: Bag<T>) = Bag(items.plus(other.items))
    operator fun minus(other: Bag<T>) = Bag(items.minus(other.items))
    operator fun times(item: T) = Bag(items.plus(item))
    operator fun div(item: T) = Bag(items.minus(item))
    override fun toString() = "$items"
}
fun <T> joined(items: Collection<T>, item: T) = items + item

class Kind<T>
inline operator fun <reified T> List<Any>.times(kind: Kind<T>) = filter { it is T }
inline operator fun <reified T> List<Any>.div(kind: Kind<T>) = filter { it !is T }

class Exchange(private val rate: Int) {
    operator fun Money.times(factor: Int) = Money(cents.times(factor).times(rate))
    private operator fun Money.div(factor: Int) = Money(cents.div(factor).times(rate))
    fun exchanged(money: Money) = seen("money", money) * seen("factor", 2)
}

interface Shape
open class Box(val size: Int) : Shape
class Crate(size: Int) : Box(size)
operator fun Crate.plus(other: Int) = size.plus(other)
operator fun Shape.minus(other: Int) = 0.times(other)
operator fun Box.minus(other: Int) = size.minus(other)

class Holder<T>(val value: T)
@Suppress("UNCHECKED_CAST")
fun numberAsText() = Holder(1) as Holder<String>

// The JVM checks the receiver only after the argument is evaluated
fun shifted(date: AtomicReference<LocalDate>) = date.get() + seen("period", Period.ofDays(1))

fun updates(wallet: Wallet?): String {
    var unsigned = 5u
    unsigned++
    var letter = 'c'
    --letter
    var money = Money(5)
    val old = money++
    var list = listOf(1, 2)
    list += 2
    val times = mutableListOf(6.seconds)
    times[seen("index", 0)] *= 2
    wallet?.money += Money(1)
    wallet!!.stamps -= "a"
    return "$unsigned $letter $old $money $list $times ${wallet.money} ${wallet.stamps}"
}

fun main() {
    println("duration " + (seen("a", 5.seconds) + seen("b", 2.seconds)))
    println("negated " + -5.seconds)
    println("unsigned " + (7u - 2u))
    println("letter " + ('c' + 1))
    println("list " + (listOf(1, 2) + 2))
    println("set " + (setOf(1, 2) + 2))
    println("nulls " + (listOf(1, null) + Integer.getInteger("missing")))
    println("decimal " + -(BigDecimal("6") * BigDecimal("2")))
    println("money " + (Money(5) + Money(2)))
    println("debt " + -Money(5))
    println("coin " + (Coin(5) + Coin(2)))
    println("meters " + (Meters(5) + Meters(2)))
    println("bags " + (Bag(listOf(1, 2)) + Bag(listOf(2))))
    println("bag " + (Bag(listOf(1, 2)) * 2))
    println("joined " + joined(setOf("a", "b"), "b"))
    println("kinds " + listOf(1, "a") * Kind<String>())
    println("exchanged " + Exchange(3).exchanged(Money(4)))
    println("date " + shifted(AtomicReference(LocalDate.of(2020, 1, 5))))
    println("nodate " + runCatching { shifted(AtomicReference()) }.exceptionOrNull()?.javaClass)
    println("nometers " + runCatching { AtomicReference<Meters>().get() + seen("m", Meters(1)) }.exceptionOrNull()?.javaClass)
    println("nonumber " + runCatching { AtomicReference<Int>().get() + seen("n", 1) }.exceptionOrNull()?.javaClass)
    println("nobag " + runCatching { AtomicReference<Bag<Int>>().get() + seen("g", Bag(listOf(1))) }.exceptionOrNull()?.javaClass)
    println("crate " + (Crate(5) + 2))
    println("polluted " + (listOf("a") + numberAsText().value))
    println("updates " + updates(Wallet(Money(5), listOf("a", "b"))))
    println("evaluated " + evaluated)
}
