package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class ArithmeticMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun skipsOperatorsWithoutAMatchingFunction() {
        val manifest = compile(
            directory,
            operators = listOf("arithmetic"),
            jvm = """
                import kotlin.time.Duration
                class Named(val name: String) {
                    operator fun plus(other: Named) = Named(name)
                    fun minus(other: Named) = Named(name)
                    operator fun times(factor: Int) = Named(name)
                    operator fun div(factor: Int) = name
                    operator fun unaryMinus() = name
                    operator fun unaryPlus() = name
                }
                interface Left
                interface Right
                class Both : Left, Right
                operator fun Both.plus(other: Int) = other
                operator fun Left.minus(other: Int) = other
                operator fun Right.minus(other: Int) = other
                operator fun <T : Any> List<T>.rem(other: T) = other
                operator fun <T : Number> List<T>.times(other: T) = other
                class Wide {
                    operator fun plus(other: Wide) = this
                    operator fun minus(other: Any) = this
                }
                class Steps {
                    operator fun plus(other: Int) = other
                    suspend operator fun minus(other: Int) = other
                }
                operator fun Wide.times(other: Int) = other
                operator fun <T> Wide.div(other: Int) = other
                operator fun <T> Steps.times(other: T) = 1
                inline operator fun <reified T> Steps.div(other: T) = 1
                inline operator fun Named.plus(block: () -> Unit): Named { block(); return this }
                inline operator fun Named.minus(block: () -> Unit): Named = this

                fun text(a: String, b: Int) = a + b
                fun mapEntry(a: Map<Int, Int>, b: Pair<Int, Int>) = a + b
                fun mapKey(a: Map<Int, Int>, b: Int) = a - b
                fun ratio(a: Duration, b: Duration) = a / b
                fun characters(a: Char) = a - 'a'
                fun notAnOperator(a: Named) = a + a
                fun otherResult(a: Named) = a * 2
                fun negatedToOtherType(a: Named) = -a
                fun ambiguous(a: Both) = a + 1
                fun narrowerBound(a: List<String>) = a % "b"
                fun widerParameter(a: Wide) = a + a
                fun suspending(a: Steps) = a + 1
                fun moreTypeParameters(a: Wide) = a * 2
                fun reified(a: Steps) = a * "b"
                fun returnsFromLambda(a: Named): Named { return a + { return a } }
                fun explicit(a: Int) = a.plus(1).unaryMinus()
                fun literals() = listOf(-1, -1L, -1.5)
                const val SECONDS = 60 * 60
            """.trimIndent(),
        ).manifest

        assertEquals(emptyList(), manifest.changes())
    }

    @Test
    fun skipsFunctionsThatTheCallCannotUse() {
        val library = compile(
            directory.resolve("library").apply { mkdirs() },
            jvm = """
                class Imported { operator fun plus(other: Int) = other; internal operator fun minus(other: Int) = other }
            """.trimIndent(),
        ).classes
        val manifest = compile(
            directory,
            operators = listOf("arithmetic"),
            classpath = listOf(library),
            common = """
                class Token {
                    operator fun plus(other: Int) = other
                    private operator fun minus(other: Int) = other
                    fun sameClass() = this + 1
                    inline fun inlined() = this + 2
                }
                operator fun Token.times(other: Int) = other
                private operator fun Token.div(other: Int) = other
                fun sameFile(a: Token) = a * 3
                class Shared { operator fun plus(other: Int) = other; internal operator fun minus(other: Int) = other }
                inline fun inlinedInternal(a: Shared) = a + 8
                private operator fun Shared.div(other: Int) = other
                class Hidden {
                    private operator fun plus(other: Int) = other
                    private operator fun minus(other: Int) = other
                    internal inline fun inlinedPrivate() = this + 9
                }
                expect operator fun Hidden.div(other: Int): Int
                expect operator fun Hidden.times(other: Int): Int
                fun expected(a: Hidden) = a / 10
            """.trimIndent(),
            jvm = """
                fun privateMember(a: Token) = a + 4
                fun privateExtension(a: Token) = a * 5
                fun internalOfThisModule(a: Shared) = a + 6
                fun internalOfOtherModule(a: Imported) = a + 7
                private operator fun Shared.times(other: Int) = other
                fun privateOfOtherFile(a: Shared) = a * 11
                actual operator fun Hidden.div(other: Int) = other
                actual operator fun Hidden.times(other: Int) = other
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "this + 1" to "this - 1", "a * 3" to "a / 3", "this + 9" to "this - 9", "a / 10" to "a * 10",
                "a + 6" to "a - 6",
            ),
            manifest.changes(),
        )
    }

    @Test
    fun callsProtectedOperatorsOfAnotherPackage() {
        val program = compile(
            directory,
            operators = listOf("arithmetic"),
            common = """
                package base
                open class Amount(val value: Int) {
                    operator fun plus(other: Int) = value.plus(other)
                    protected operator fun minus(other: Int) = value.minus(other)
                    protected operator fun times(other: Int) = value.times(other)
                    protected operator fun div(other: Int) = value.div(other)
                    protected operator fun unaryMinus() = Amount(value.unaryMinus())
                }
            """.trimIndent(),
            jvm = """
                import base.Amount
                class Price(value: Int) : Amount(value) {
                    fun raised() = this + 2
                    fun doubled() = { this * 2 }
                    fun negated() = -this
                }
                fun main() {
                    println("raised " + Price(6).raised())
                    println("doubled " + Price(6).doubled()())
                    println("negated " + Price(6).negated().value)
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf("raised 8", "doubled 12", "negated -6"),
            ("this + 2" to "this - 2") to listOf("raised 4"),
            ("this * 2" to "this / 2") to listOf("doubled 3"),
            ("-this" to "this") to listOf("negated 6"),
        )
    }
}
