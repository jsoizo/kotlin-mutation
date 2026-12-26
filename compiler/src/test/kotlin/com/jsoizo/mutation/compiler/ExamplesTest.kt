package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.MutationOperator
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir

private const val UPDATE_COMMAND = "./gradlew :compiler:updateExamples"

/** Checks the programs in `src/test/examples`. See the README there. */
class ExamplesTest {
    @TempDir
    lateinit var directory: File

    private val examples = examples()

    @TestFactory
    fun mutantsBehaveLikeTheirReplacements(): List<DynamicTest> = examples.map { example ->
        dynamicTest(example.name) { ProgramRunner().use { it.checkExample(example, directory.resolve(example.name)) } }
    }

    @Test
    fun everyListBelongsToAnExample() {
        val lists = File(System.getProperty("examples")).listFiles().orEmpty().filter { it.extension == "txt" }
        assertEquals(emptySet(), lists.toSet() - examples.flatMap { listOf(it.mutantList, it.skippedList) }.toSet())
    }

    @Test
    fun coversEveryOperator() {
        assertEquals(MutationOperator.entries.map { it.id }.toSet(), examples.flatMap { it.operators }.toSet())
    }
}

internal val updatesExamples = System.getProperty("updateExamples") != null

internal fun examples(): List<Example> =
    File(System.getProperty("examples")).listFiles().orEmpty().filter { it.extension == "kt" }.sorted().map(::Example)

internal class Example(file: File) {
    val name: String = file.nameWithoutExtension
    val source = file.readText().replace("\r\n", "\n")
    val operators = source.lineSequence().first().removePrefix("// operators: ").split(", ")
    val mutantList: File = file.resolveSibling("$name.mutants.txt")
    val skippedList: File = file.resolveSibling("$name.skipped.txt")
}

/** [expected] is null if the source with the replacement does not compile. */
private class ComparedMutant(
    val description: String,
    val expected: List<String>?,
    val actual: List<String>,
    val reachedInBaseline: Boolean,
)

private fun ProgramRunner.checkExample(example: Example, directory: File) {
    fun subdirectory(name: String) = directory.resolve(name).apply { mkdirs() }
    val listed = compile(subdirectory("listed"), jvm = example.source, operators = example.operators).manifest
    val sources = listOf(example.source) + listed.map { example.source.withReplacement(it) }
    val variants = compileVariants(subdirectory("variants"), sources)
    val original = run(checkNotNull(variants.first()), "${example.name}.kt").output
    assertTrue(original.none { it.startsWith(UNCAUGHT) }, "${example.name}.kt fails: ${original.takeLast(2)}")

    // Every operator is embedded, so that mutants that disturb each other are found
    val program = compile(subdirectory("embedded"), jvm = example.source)
    val embedded = MainFunction(program.classes, "JvmKt")
    assertEquals(original, run(embedded, "The program without a mutation").output, "Output outside of a mutation run")
    val baseline = run(embedded, "The baseline", mutationId = 0)
    assertEquals(original, baseline.output, "Output of the baseline")
    val ids = program.manifest.associate { (it - "id") to it.id }
    val mutants = listed.zip(variants.drop(1)) { mutant, variant ->
        val description = mutant.describe()
        val id = ids.getValue(mutant - "id")
        val expected = variant?.let { run(it, "The replacement of $description").output }
        ComparedMutant(description, expected, run(embedded, "The mutant $description", id).output, id in baseline.hits)
    }

    val lines = mutants.map { it.description + it.mark(original) }
    if (updatesExamples) example.mutantList.writeText(lines.joinToString("") { "$it\n" })
    val different = mutants.filter { it.isDifferent() }
    assertTrue(
        different.isEmpty(),
        "Mutants that differ from their replacement:\n" + different.joinToString("\n") { it.difference() },
    )
    val unreached = mutants.filter { it.expected != original && !it.reachedInBaseline }
    assertTrue(
        unreached.isEmpty(),
        "Mutants that the baseline does not reach:\n" + unreached.joinToString("\n") { it.description },
    )
    assertListed(lines, example.mutantList)
}

internal fun String.withReplacement(mutant: JsonObject): String {
    fun offset(line: String, column: String) =
        lineSequence().take(mutant.text(line).toInt() - 1).sumOf { it.length + 1 } + mutant.text(column).toInt() - 1
    val start = offset("line", "column")
    val end = offset("endLine", "endColumn")
    assertEquals(mutant.text("original"), substring(start, end))
    return replaceRange(start, end, mutant.text("replacement"))
}

internal fun JsonObject.describe(): String {
    val change = "${text("original")} → ${text("replacement")}".replace("\n", "\\n")
    return "${text("line")}:${text("column")} ${text("mutatorName")}  $change"
}

private fun ComparedMutant.mark(original: List<String>): String = when (expected) {
    null -> {
        val failure = actual.newFailure(original)?.let { ", and the mutant throws $it" }.orEmpty()
        "  [not compared: the replacement does not compile$failure]"
    }
    original -> "  [no effect: prints the same as the original]"
    else -> ""
}

private val smartCastFailure = Regex("NullPointerException|ClassCastException")

/** Returns the exception of a failed smart cast in this output that is not in the output of the [original] program. */
internal fun List<String>.newFailure(original: List<String>): String? =
    (this - original.toSet()).firstNotNullOfOrNull { smartCastFailure.find(it)?.value }

private fun ComparedMutant.isDifferent() = expected != null && expected != actual

private fun ComparedMutant.difference(): String {
    val changed = (0 until maxOf(expected.orEmpty().size, actual.size))
        .filter { expected?.getOrNull(it) != actual.getOrNull(it) }
        .take(3)
        .map { "  output line ${it + 1}: expected <${expected?.getOrNull(it)}>, but was <${actual.getOrNull(it)}>" }
    return (listOf(description) + changed).joinToString("\n")
}

internal fun assertListed(lines: List<String>, file: File) {
    assertTrue(file.exists(), "${file.name} is missing. Create it with `$UPDATE_COMMAND` and check every line.")
    val listed = file.readLines()
    val changes = (listed - lines).map { "- $it" } + (lines - listed).map { "+ $it" }
    // The message of assertEquals would repeat both lists
    assertTrue(
        listed == lines,
        "${file.name} is out of date. If the changes are right, run `$UPDATE_COMMAND`.\n${changes.joinToString("\n")}",
    )
}
