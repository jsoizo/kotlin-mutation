package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class IncrementMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun changesVariablesPropertiesAndElements() {
        val program = compile(
            directory,
            operators = listOf("increment"),
            jvm = """
                class Counter(var count: Int) {
                    private var hidden = 1
                    init { hidden += 4 }
                    fun hidden(): Int { hidden++; return hidden }
                }
                var evaluations = listOf<String>()
                fun <T> seen(name: String, value: T): T { evaluations = evaluations + name; return value }
                fun postfix(): String { var i = 5; val old = i++; return "${'$'}old,${'$'}i" }
                fun prefix(): String { var i = 5; val new = --i; return "${'$'}new,${'$'}i" }
                fun statement(): Long { var i = 5L; i++; return i }
                fun nullable(counter: Counter?): Int? { counter?.count++; return counter?.count }
                fun main() {
                    println("postfix " + postfix())
                    println("prefix " + prefix())
                    println("statement " + statement())
                    val counter = Counter(5)
                    println("property " + seen("p", counter).count++ + "," + counter.count)
                    println("nullable " + nullable(counter))
                    println("hidden " + counter.hidden())
                    val array = intArrayOf(5, 6)
                    array[seen("i", 0)]++
                    array[seen("j", 1)] += seen("k", 2)
                    println("array " + array.toList())
                    val list = mutableListOf(5.0)
                    list[0] *= 2
                    println("list " + list)
                    counter.count /= 2
                    counter.count -= 1
                    println("assigned " + counter.count)
                    var captured = 7
                    run { captured %= 4 }
                    println("captured " + captured)
                    println("evaluated " + evaluations.joinToString(""))
                }
            """.trimIndent(),
        )

        program.assertMutantOutputs(
            original = listOf(
                "postfix 5,6", "prefix 4,4", "statement 6", "property 5,6", "nullable 7", "hidden 6",
                "array [6, 8]", "list [10.0]", "assigned 2", "captured 3", "evaluated pijk",
            ),
            ("hidden += 4" to "hidden -= 4") to listOf("hidden -2"),
            ("hidden++" to "hidden--") to listOf("hidden 4"),
            ("i++" to "i--") to listOf("postfix 5,4"),
            ("--i" to "++i") to listOf("prefix 6,6"),
            ("i++" to "i--") to listOf("statement 4"),
            ("counter?.count++" to "counter?.count--") to listOf("nullable 5", "assigned 1"),
            ("""seen("p", counter).count++""" to """seen("p", counter).count--""") to
                listOf("property 5,4", "nullable 5", "assigned 1"),
            ("""array[seen("i", 0)]++""" to """array[seen("i", 0)]--""") to listOf("array [4, 8]"),
            ("""array[seen("j", 1)] += seen("k", 2)""" to """array[seen("j", 1)] -= seen("k", 2)""") to listOf("array [6, 4]"),
            ("list[0] *= 2" to "list[0] /= 2") to listOf("list [2.5]"),
            ("counter.count /= 2" to "counter.count *= 2") to listOf("assigned 13"),
            ("counter.count -= 1" to "counter.count += 1") to listOf("assigned 4"),
            ("captured %= 4" to "captured *= 4") to listOf("captured 28"),
        )
    }

    @Test
    fun recordsTheWholeExpression() {
        val manifest = compile(
            directory,
            operators = listOf("increment"),
            jvm = """
                class Counter(var count: Int)
                fun forms(counter: Counter, array: IntArray) {
                    var i = 0
                    i /* ++ */ ++
                    (counter).count++
                    array[i++]--
                    counter.count /* += */ += 2
                }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 4, 5, 4, 18, "i /* ++ */ ++", "i /* ++ */ --", mutatorName = "UpdateOperator"),
                record(2, 5, 5, 5, 22, "(counter).count++", "(counter).count--", mutatorName = "UpdateOperator"),
                record(3, 6, 5, 6, 17, "array[i++]--", "array[i++]++", mutatorName = "UpdateOperator"),
                record(4, 6, 11, 6, 14, "i++", "i--", mutatorName = "UpdateOperator"),
                record(
                    5, 7, 5, 7, 32, "counter.count /* += */ += 2", "counter.count /* += */ -= 2",
                    mutatorName = "AssignmentOperator",
                ),
            ),
            manifest,
        )
    }

    @Test
    fun changesOnlyNumericPrimitives() {
        val manifest = compile(
            directory,
            operators = listOf("increment"),
            jvm = """
                class Version(val major: Int) { operator fun inc() = Version(major.inc()) }
                fun others(names: MutableList<String>) {
                    var char = 'a'
                    char++
                    char += 1
                    var unsigned = 1u
                    unsigned++
                    var text = "a"
                    text += 1
                    names += "b"
                    var version = Version(1)
                    version++
                    var number = 1
                    number = number + 1
                    number++
                }
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("number++" to "number--"), manifest.changes())
    }
}
