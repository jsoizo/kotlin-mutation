package com.jsoizo.mutation.compiler

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.io.TempDir

class ConditionMutationTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun fixesConditionsToTrueOnlyWhenAnotherSideFollows() {
        val changes = changes(
            "condition",
            """
                fun withElse(a: Boolean) = if (a) 1 else 2
                fun withoutElse(b: Int) { if ((b == 1)) println() }
                fun chain(c: Boolean, d: Boolean) = if (c) 1 else if (d) 2 else 3
                fun openChain(e: Boolean, f: List<Int>) { if (e) println(1) else if (f.isEmpty()) println(2) }
                fun constant() = if (true) 1 else 2
                fun loop(g: Boolean) { while (g) println() }
            """,
        )

        assertEquals(
            listOf(
                "a" to "false", "a" to "true",
                "b == 1" to "false",
                "c" to "false", "c" to "true", "d" to "false", "d" to "true",
                "e" to "false", "e" to "true", "f.isEmpty()" to "false",
                "true" to "false",
            ),
            changes,
        )
    }

    @Test
    fun keepsOneOfTwoOperandsWithTheSameText() {
        assertEquals(listOf("a && a" to "a"), changes("logical-operand", "fun same(a: Boolean) = a && a"))
    }

    @Test
    fun fixesWhenBranchesToFalseUnlessNothingElseCanMatch() {
        val changes = changes(
            "condition",
            """
                sealed interface Shape { object Dot : Shape; class Box(val size: Int) : Shape }
                enum class Light { RED, GREEN }
                fun withElse(a: Boolean, b: Boolean) = when { a -> 1; b -> 2; else -> 3 }
                fun withoutElse(c: Boolean, n: Int) { when { c -> println() }; when (n) { 5 -> println() } }
                fun subject(x: Any, l: List<Any>) = when (x) {
                    1, 2, /* 0, */ 3 -> 1
                    in l, !in l -> 2
                    is String if x.length > 1 && l.isEmpty() -> 3
                    !is Int -> 4
                    else -> 5
                }
                fun commaWithWrittenOr(p: Boolean, q: Boolean) = when (true) { (p || q), !p -> 1; else -> 2 }
                fun sealedExpression(s: Shape) = when (s) { is Shape.Dot -> 0; is Shape.Box -> s.size }
                fun sealedStatement(s: Shape) { when (s) { is Shape.Dot -> println(); is Shape.Box -> println() } }
                fun sealedWithElse(s: Shape) = when (s) { is Shape.Dot -> 0; else -> 1 }
                fun enumExpression(l: Light) = when (l) { Light.RED -> 0; Light.GREEN -> 1 }
                fun enumStatement(l: Light) { when (l) { Light.RED -> println(); Light.GREEN -> println() } }
                fun booleanExpression(d: Boolean) = when (d) { true -> 0; false -> 1 }
            """,
        )

        assertEquals(
            listOf(
                "a", "b", "c", "5", "1, 2, /* 0, */ 3", "in l, !in l", "is String if x.length > 1 && l.isEmpty()", "!is Int",
                "(p || q), !p", "is Shape.Dot",
            ).map { it to "false" },
            changes,
        )
    }

    @Test
    fun handlesBranchesWithManyValues() {
        val values = (1..60).joinToString()

        assertEquals(
            listOf(values to "false"),
            changes("condition", "fun f(x: Int) = when (x) { $values -> 1; else -> 2 }"),
        )
    }

    @Test
    fun distinguishesAnExplicitElseFromTheGeneratedExhaustivenessFallback() {
        assertEquals(
            listOf("a" to "false", "true" to "false"),
            changes(
                "condition",
                """
                    fun noWhenBranchMatchedException() = 0
                    fun throwNoWhenBranchMatchedException() = 0
                    fun f(a: Boolean) = when { a -> 1; else -> noWhenBranchMatchedException() }
                    fun g(a: Boolean) = when (a) { true -> 1; else -> throwNoWhenBranchMatchedException() }
                """,
            ),
        )
    }

    @Test
    fun keepsOneOperandOfWrittenLogicalOperators() {
        val changes = changes(
            "logical-operand",
            """
                fun both(a: Boolean, b: Boolean) = a && b
                fun either(a: Boolean, b: Boolean) = a /* || */ || b
                fun nested(a: Boolean, b: Boolean, c: Boolean) = (a || b) && c && (b || !c)
                fun calls(l: List<Int>) = l.any { it > 0 || it < -5 } && (l).isNotEmpty()
                fun loop(a: Boolean, b: Boolean) { while (a && b) println() }
                fun comma(x: Int) = when (x) { 1, 2 -> true; else -> false }
                fun guard(x: Any, a: Boolean, b: Boolean) = when (x) { is String if a || b -> 1; else -> 2 }
                fun simpleGuard(x: Any, a: Boolean) = when (x) { is String if a -> 1; else -> 2 }
            """,
        )

        assertEquals(
            listOf(
                "a && b" to "a", "a && b" to "b",
                "a /* || */ || b" to "a", "a /* || */ || b" to "b",
                "(a || b) && c" to "(a || b)", "(a || b) && c" to "c",
                "(a || b) && c && (b || !c)" to "(a || b) && c", "(a || b) && c && (b || !c)" to "(b || !c)",
                "a || b" to "a", "a || b" to "b",
                "b || !c" to "b", "b || !c" to "!c",
                "l.any { it > 0 || it < -5 } && (l).isNotEmpty()" to "l.any { it > 0 || it < -5 }",
                "l.any { it > 0 || it < -5 } && (l).isNotEmpty()" to "(l).isNotEmpty()",
                "it > 0 || it < -5" to "it > 0", "it > 0 || it < -5" to "it < -5",
                "a && b" to "a", "a && b" to "b",
                "a || b" to "a", "a || b" to "b",
            ),
            changes,
        )
    }

    @Test
    fun negatesChecksOutsideOfConditions() {
        val manifest = compile(
            directory,
            operators = listOf("negation"),
            jvm = """
                class Flag { operator fun not() = this }
                fun equality(a: Int, b: Int) = listOf(a == b, (a) /* != */ != (b))
                fun identity(a: Any?, b: Any?) = listOf(a === b, a !== b, a.hashCode() == b?.hashCode())
                fun type(a: Any) = listOf(a is String, (a) !is String)
                fun range(a: Int, l: List<Int>) = listOf(a in l, l.size !in 1..a)
                fun not(a: Boolean, l: List<Int>) = listOf(!a, !l.isEmpty(), ! (a || l.isEmpty()), !!a, a.not())
                fun whole(a: Int, b: Int) = !(a == b) || listOf((a == b).not()).isEmpty()
                fun loop(l: MutableList<Int>) { while (!l.isEmpty()) l.removeAt(0) }
                fun branchResult(a: Boolean, b: Int) = if (a) b == 1 else b == 2
                fun custom(flag: Flag) = !flag
            """.trimIndent(),
        ).manifest

        assertEquals(
            listOf(
                Triple("EqualityOperator", "a == b", "a != b"),
                Triple("EqualityOperator", "(a) /* != */ != (b)", "(a) /* != */ == (b)"),
                Triple("EqualityOperator", "a === b", "a !== b"),
                Triple("EqualityOperator", "a !== b", "a === b"),
                Triple("EqualityOperator", "a.hashCode() == b?.hashCode()", "a.hashCode() != b?.hashCode()"),
                Triple("EqualityOperator", "a is String", "a !is String"),
                Triple("EqualityOperator", "(a) !is String", "(a) is String"),
                Triple("EqualityOperator", "a in l", "a !in l"),
                Triple("EqualityOperator", "l.size !in 1..a", "l.size in 1..a"),
                Triple("BooleanLiteral", "!a", "a"),
                Triple("BooleanLiteral", "!l.isEmpty()", "l.isEmpty()"),
                Triple("BooleanLiteral", "! (a || l.isEmpty())", "(a || l.isEmpty())"),
                Triple("BooleanLiteral", "!!a", "!a"),
                Triple("EqualityOperator", "a == b", "a != b"),
                Triple("BooleanLiteral", "!l.isEmpty()", "l.isEmpty()"),
                Triple("EqualityOperator", "b == 1", "b != 1"),
                Triple("EqualityOperator", "b == 2", "b != 2"),
            ),
            manifest.map { Triple(it.text("mutatorName"), it.text("original"), it.text("replacement")) },
        )
    }

    @Test
    fun doesNotNegateConditionsAndOperands() {
        val changes = changes(
            "negation",
            """
                fun conditions(a: Int, b: Any, l: List<Int>) {
                    if (a == 1) println() else if (!l.isEmpty()) println()
                    if (!(a == 2)) println()
                    when { a != 3 -> println() }
                    when (b) { 1, 2 -> println(); is String -> println(); !in l -> println() }
                }
                fun operands(a: Int, b: Any, l: List<Int>) = a == 4 && (b !is String || !l.isEmpty()) && a in l
                fun insideOperands(a: Int, l: List<Int>) = a > 5 && l.any { it == 5 }
            """,
        )

        assertEquals(listOf("it == 5" to "it != 5"), changes)
    }

    private fun changes(operator: String, jvm: String) =
        compile(directory, operators = listOf(operator), jvm = jvm.trimIndent()).manifest.changes()
}
