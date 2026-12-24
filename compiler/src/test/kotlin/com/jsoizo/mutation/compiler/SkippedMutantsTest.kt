package com.jsoizo.mutation.compiler

import java.io.File
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir

/** Checks the lists of skipped changes in `src/test/examples`. See the README there. */
@UsesTestPlugin
class SkippedMutantsTest {
    @TempDir
    lateinit var directory: File

    @TestFactory
    fun skipsOnlyChangesThatBreakTheProgram(): List<DynamicTest> =
        examples().filter { it.skippedList.exists() }.map { example ->
            dynamicTest(example.name) { checkSkipped(example, directory.resolve(example.name)) }
        }
}

private fun checkSkipped(example: Example, directory: File) {
    fun subdirectory(name: String) = directory.resolve(name).apply { mkdirs() }
    val kept = compile(subdirectory("kept"), jvm = example.source, operators = example.operators).manifest
    val plugin = testPlugin(subdirectory("plugin"), RequiredCodeRegistrar::class)
    val all = compile(subdirectory("all"), jvm = example.source, operators = example.operators, plugin = plugin)
    val skipped = all.manifest.filter { it - "id" !in kept.map { mutant -> mutant - "id" } }
    val variants = compileVariants(
        subdirectory("variants"), listOf(example.source) + skipped.map { example.source.withReplacement(it) },
    )
    val lines = ProgramRunner().use { runner ->
        fun run(id: Int) = runner.run(MainFunction(all.classes, "JvmKt"), "The skipped mutant $id", id).output
        val original = run(BASELINE)
        skipped.zip(variants.drop(1)) { mutant, variant ->
            val mark = when {
                run(mutant.id).newFailure(original) != null -> ""
                variant != null -> "  [could be kept: the change compiles and runs]"
                else -> "  [could be kept: the mutant runs]"
            }
            mutant.describe() + mark
        }
    }
    if (updatesExamples) example.skippedList.writeText(lines.joinToString("") { "$it\n" })
    assertListed(lines, example.skippedList)
}

private const val BASELINE = 0

class RequiredCodeRegistrar : TestOperatorsRegistrar(mutationOperators, skipsRequiredCode = false)
