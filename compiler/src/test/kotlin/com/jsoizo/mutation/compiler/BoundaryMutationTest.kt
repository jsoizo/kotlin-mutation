package com.jsoizo.mutation.compiler

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class BoundaryMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun recordsRangeAndTextOfTheMutatedExpression() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                fun plain(a: Int, b: Int) = a < b
                fun commented(a: Int, b: Int) = (a) /* < /* < */ */ < (b)
                fun multiline(a: Int, b: Int) = (a // <
                    <
                    b)
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 29, 1, 34, "a < b", "a <= b"),
                record(2, 2, 33, 2, 58, "(a) /* < /* < */ */ < (b)", "(a) /* < /* < */ */ <= (b)"),
                record(3, 3, 34, 5, 6, "a // <\n    <\n    b", "a // <\n    <=\n    b"),
            ),
            manifest,
        )
    }

    @Test
    fun switchesWhetherTheBoundaryIsIncludedForAnyOperands() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                import kotlin.math.abs
                class Version(val major: Int)
                operator fun Version.compareTo(other: Version) = major.compareTo(other.major)
                object Reversed {
                    operator fun Version.compareTo(other: Version) = other.major.compareTo(major)
                    fun member(v: Version, w: Version) = v > w
                }
                fun property(v: Version) = v.major < 3
                fun callResult(v: Version, limit: Int) = abs(v.major) <= limit
                fun mixedTypes(a: Int, b: Long) = a + 1 > b
                fun floating(a: Double) = a >= 0.5
                fun string(a: String, b: String) = a < b
                fun unsigned(a: UInt, b: UInt) = a <= b
                fun extension(v: Version, w: Version) = v > w
                fun <T : Comparable<T>> generic(a: T, b: T) = a >= b
                fun explicit(a: String, b: String) = a.compareTo(b) < 0
                fun typeArguments(s: String) = s.map<Int> { it.code }.size > 1
                fun safeCall(s: String?, limit: Int) = (s?.length ?: 0) <= (limit)
                fun smartCast(a: Any, b: Int?) = a is Int && b != null && a >= b
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                "v > w" to "v >= w",
                "v.major < 3" to "v.major <= 3",
                "abs(v.major) <= limit" to "abs(v.major) < limit",
                "a + 1 > b" to "a + 1 >= b",
                "a >= 0.5" to "a > 0.5",
                "a < b" to "a <= b",
                "a <= b" to "a < b",
                "v > w" to "v >= w",
                "a >= b" to "a > b",
                "a.compareTo(b) < 0" to "a.compareTo(b) <= 0",
                "s.map<Int> { it.code }.size > 1" to "s.map<Int> { it.code }.size >= 1",
                "(s?.length ?: 0) <= (limit)" to "(s?.length ?: 0) < (limit)",
                "a >= b" to "a > b",
            ),
            manifest.changes(),
        )
    }

    @Test
    fun ignoresOperatorCharactersInsideComments() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                fun atLeast(a: Int, b: Int) = a /* > <= */ >= b
                fun above(a: Int, b: Int) = (a // >=
                    > /* < */ b)
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("a /* > <= */ >= b" to "a /* > <= */ > b", "a // >=\n    > /* < */ b" to "a // >=\n    >= /* < */ b"),
            manifest.changes(),
        )
    }

    @Test
    fun recordsNestedComparisonsSeparately() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                fun nested(a: Int, b: Int, c: Int) = (a < b) >= (b > c)
                fun argument(a: List<Int>, b: Int) = a.count { it <= b } < b
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 38, 1, 56, "(a < b) >= (b > c)", "(a < b) > (b > c)"),
                record(2, 1, 39, 1, 44, "a < b", "a <= b"),
                record(3, 1, 50, 1, 55, "b > c", "b >= c"),
                record(4, 2, 38, 2, 61, "a.count { it <= b } < b", "a.count { it <= b } <= b"),
                record(5, 2, 48, 2, 55, "it <= b", "it < b"),
            ),
            manifest,
        )
    }

    @Test
    fun recordsComparisonsOnLoopVariablesAndDestructuredParameters() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                fun loopVariable(limit: Int): Boolean {
                    for (i in 10..11) if (i < limit) return true
                    return false
                }
                fun destructuredLoop(pairs: List<Pair<Int, Int>>, limit: Int): Boolean {
                    for ((x, _) in pairs) if (x > limit) return true
                    return false
                }
                fun destructuredLambda(limit: Int) = listOf(10 to 0).any { (x, _) -> x <= limit }
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf("i < limit" to "i <= limit", "x > limit" to "x >= limit", "x <= limit" to "x < limit"),
            manifest.changes(),
        )
    }

    @Test
    fun skipsConstantsAnnotationArgumentsAndGeneratedComparisons() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            jvm = """
                annotation class Enabled(val value: Boolean, val nested: BooleanArray = [])
                const val CONSTANT = 1 < 2
                object Constants { const val MEMBER = 3 > 2 }
                @Enabled(1 <= 2, [2 >= 1]) class Annotated(val a: Int)
                data class Generated(val a: Int, val b: String)
                fun loop(a: Int, range: IntRange) { for (i in 0..a) check(i in range) }
                fun plain(a: Int, b: Int) = a < b
            """.trimIndent(),
        ).manifest

        assertEquals(listOf("a < b" to "a <= b"), manifest.changes())
    }

    @Test
    fun assignsIdsInRelativePathAndSourceOrder() {
        val nested = directory.resolve("Ahead/Last.kt").apply {
            parentFile.mkdirs()
            writeText(
                """
                    fun first(a: Int, b: Int) = a < b
                    fun later(a: Int, b: Int) = b < a
                """.trimIndent(),
            )
        }
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            common = "fun upper(a: Int, b: Int) = b < a",
            jvm = "fun plain(a: Int, b: Int) = a < b",
            extraSources = listOf(nested),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 29, 1, 34, "a < b", "a <= b", file = "Ahead/Last.kt"),
                record(2, 2, 29, 2, 34, "b < a", "b <= a", file = "Ahead/Last.kt"),
                record(3, 1, 29, 1, 34, "b < a", "b <= a", file = "Common.kt"),
                record(4, 1, 29, 1, 34, "a < b", "a <= b"),
            ),
            manifest,
        )
    }

    @Test
    fun skipsCopiedExpectDefaultsEvenWhenActualSourceMatches() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            common = "expect fun early(hour: Int, limit: Int, early: Boolean = hour < limit): Boolean",
            jvm = """
                actual fun early(hour: Int, limit: Int, early: Boolean)/*hour < limit */: Boolean = early && hour < limit
                fun ordinary(a: Int, b: Int, early: Boolean = a < b) = early
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                record(1, 1, 94, 1, 106, "hour < limit", "hour <= limit"),
                record(2, 2, 47, 2, 52, "a < b", "a <= b"),
            ),
            manifest,
        )
    }

    @Test
    fun skipsDefaultArgumentsOfExpectDeclarations() {
        val manifest = compile(
            directory,
            operators = listOf("boundary"),
            common = "expect fun early(hour: Int, limit: Int, early: Boolean = hour < limit): Boolean",
            jvm = """
                actual fun early(hour: Int, limit: Int, early: Boolean): Boolean = early
                fun plain(a: Int, b: Int) = a < b
            """.trimIndent(),
        ).manifest

        assertEquals(listOf(record(1, 2, 29, 2, 34, "a < b", "a <= b")), manifest)
    }

    @Test
    fun listsCompiledSourcesThatResolveOutsideTheModule() {
        val module = directory.resolve("module").apply { mkdir() }
        val shared = directory.resolve("module-shared").apply { mkdir() }
        val direct = shared.resolve("Direct.kt").apply { writeText("fun direct(a: Int, b: Int) = a < b") }
        val linked = shared.resolve("Linked.kt").apply { writeText("fun linked(a: Int, b: Int) = a < b") }
        val link = module.resolve("Link.kt")
        Files.createSymbolicLink(link.toPath(), linked.toPath())

        val program = compile(
            directory,
            operators = listOf("boundary"),
            jvm = "fun plain(a: Int, b: Int) = a < b",
            sourceRoot = module,
            extraSources = listOf(direct, link),
        )

        assertEquals(listOf(record(1, 1, 29, 1, 34, "a < b", "a <= b")), program.manifest)
        assertEquals(listOf("../module-shared/Direct.kt", "../module-shared/Linked.kt"), program.skippedSources)
    }
}
