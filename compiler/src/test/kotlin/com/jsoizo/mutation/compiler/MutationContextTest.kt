package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.MutatorName
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.junit.jupiter.api.io.TempDir

@UsesTestPlugin
class MutationContextTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun coversTheWholeSourceTextOfABranchCondition() {
        val conditions = listOf(
            "r.items.isEmpty()",
            "(r.next ?: r).ok()",
            "((r)).ok()",
            "((r.next ?: r)/* ) */ // )\n    .named(\"(\")).ok()",
            "r.next?.next?.ok() == true",
            "(r.next?.next)!!.ok()",
            "(r as R).ok()",
            "r at 1",
            "!r.ok()",
            "1 in r.items",
            "r.next!!.ok()",
            "(r.ok() || r.ok()) && r.ok()",
            "r.run { ok() }",
            "with(r) { ok() }",
            "r.checks[0]()",
            "r.Inner().ok()",
            "Config.ok()",
            "f.getParentFile().getName().isEmpty()",
        )
        val functions = conditions.withIndex().joinToString("\n") { (index, condition) ->
            "fun f$index(r: R, f: File) = if ($condition) 1 else 2"
        }
        val manifest = compile(
            directory,
            jvm = """
                import java.io.File
                object Config { fun ok() = true }
                class R(val items: List<Int>, val next: R?, val checks: List<() -> Boolean>) {
                    fun ok() = true
                    fun named(name: String) = this
                    infix fun at(n: Int) = true
                    inner class Inner { fun ok() = true }
                }
            """.trimIndent() + "\n" + functions,
            plugin = testPlugin(directory, BranchConditionRegistrar::class),
        ).manifest

        assertEquals(conditions, manifest.map { it.text("original") })
    }

    @Test
    fun coversQualifiersAndReceiversOfJavaMembers() {
        val conditions = listOf(
            "System.getProperty(\"a\").isEmpty()",
            "java.io.File.separator.isEmpty()",
            "Outer.Nested().ok()",
            "Color.RED.ok()",
            "kotlin.collections.listOf(1).isEmpty()",
            "points[0].x.equals(1)",
            "ok(1..points.size)",
        )
        val functions = conditions.withIndex().joinToString("\n") { (index, condition) ->
            "fun f$index(points: Array<Point>) = if ($condition) 1 else 2"
        }
        val manifest = compile(
            directory,
            jvm = """
                import java.awt.Point
                class Outer { class Nested { fun ok() = true } }
                enum class Color { RED; fun ok() = true }
                fun ok(range: IntRange) = true
            """.trimIndent() + "\n" + functions,
            plugin = testPlugin(directory, BranchConditionRegistrar::class),
        ).manifest

        assertEquals(conditions, manifest.map { it.text("original") })
    }

    @Test
    fun ignoresCodeGeneratedByTheCompiler() {
        val manifest = compile(
            directory,
            jvm = """
                import kotlin.properties.Delegates
                var delegated by Delegates.observable(1) { _, _, _ -> println() }
                fun references(numbers: List<Int>) = numbers.forEach(::println)
                fun adapted(numbers: List<Int>) = numbers.map(::optional)
                fun optional(a: Int, b: Int = 2) = maxOf(a, b)
            """.trimIndent(),
            plugin = testPlugin(directory, EveryCallRegistrar::class),
        ).manifest

        assertEquals(listOf("observable", "println", "forEach", "map", "maxOf"), manifest.map { it.text("replacement") })
    }
}

class BranchConditionRegistrar : TestOperatorsRegistrar(
    listOf(
        MutantFinder(enabledByDefault = true) { expression ->
            val branch = parentOf(expression) as? IrBranch
            val written = branch?.condition == expression && expression !is IrConst
            if (written && (parentOf(branch) as IrWhen).origin == IrStatementOrigin.IF) listOfNotNull(unchanged(expression)) else emptyList()
        },
    ),
)

@OptIn(UnsafeDuringIrConstructionAPI::class)
class EveryCallRegistrar : TestOperatorsRegistrar(
    listOf(MutantFinder(enabledByDefault = true) { expression ->
        listOfNotNull((expression as? IrCall)?.let { unchanged(it, it.symbol.owner.name.asString()) })
    }),
)

private fun MutationContext.unchanged(expression: IrExpression, replacement: String = ""): Mutant? =
    rangeOf(expression)?.let { Mutant(MutatorName.EqualityOperator, it, replacement, embed = { current -> current }) }
