package com.jsoizo.komutant.compiler

import com.jsoizo.komutant.contract.ManifestEntry
import com.jsoizo.komutant.contract.Mutation
import com.jsoizo.komutant.contract.MutationManifest
import com.jsoizo.komutant.contract.SkippedMutation
import java.io.File
import kotlinx.serialization.json.Json
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.ir.IrFileEntry
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.FqName

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class MutationIrExtension(
    private val manifest: File,
    sourceRoot: File,
    buildRoot: File,
    private val operators: List<MutantFinder>,
    private val messageCollector: MessageCollector,
    private val skipsRequiredCode: Boolean = true,
    excludedCalls: List<String> = emptyList(),
    private val sourceFilter: SourceFilter = SourceFilter(),
) : IrGenerationExtension {
    private val sourceRoot = sourceRoot.canonicalFile.toPath()
    private val buildRoot = buildRoot.canonicalFile.toPath()
    private val excludedCalls = excludedCalls.map { pattern ->
        pattern.split('*').joinToString(".*", transform = Regex::escape).toRegex()
    }

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val builtIns = pluginContext.irBuiltIns
        val select by lazy {
            val name = FqName("com.jsoizo.komutant.runtime.select")
            moduleFragment.files
                .asSequence()
                .flatMap { it.declarations }
                .filterIsInstance<IrSimpleFunction>()
                .singleOrNull { function ->
                    function.fqNameWhenAvailable == name &&
                        function.returnType == builtIns.booleanType &&
                        function.parameters.singleOrNull()?.type == builtIns.intType
                }
                ?.symbol ?: error("Komutant requires a top-level com.jsoizo.komutant.runtime.select(Int): Boolean")
        }

        val skippedSources = sortedSetOf<String>()
        val files =
            moduleFragment.files
                .mapNotNull { file ->
                    val source = File(file.fileEntry.name).canonicalFile
                    val path = source.toPath()
                    when {
                        path.startsWith(buildRoot) || !source.isFile -> null
                        !path.startsWith(sourceRoot) -> {
                            skippedSources += sourceRoot.relativize(path).toFile().invariantSeparatorsPath
                            null
                        }
                        else -> sourceRoot.relativize(path).toFile().invariantSeparatorsPath to file
                    }
                }
                .sortedBy { (path, _) -> path }

        val selectedFiles =
            files.filter { (path, _) -> sourceFilter.selects(path) }.map { (path, file) -> SelectedFile(path, file) }
        val invalidSuppressions = selectedFiles.flatMap { selected ->
            selected.invalidSuppressions.map { selected.file.fileEntry to it }
        }
        invalidSuppressions.forEach { (entry, invalid) ->
            messageCollector.report(CompilerMessageSeverity.ERROR, invalid.problem, entry.locationOf(invalid.comment))
        }
        if (invalidSuppressions.isNotEmpty()) return

        val foundByFile = selectedFiles.map { selected ->
            val path = selected.path
            val file = selected.file
            val candidates = file.mutationCandidateExpressions()
            val context =
                MutationContext(
                    selected.source,
                    builtIns,
                    candidates.parents,
                    // The replacement of the deprecated function does not exist in Kotlin 2.3.10
                    @Suppress("DEPRECATION") pluginContext::referenceFunctions,
                    skipsRequiredCode,
                    excludedCalls,
                )
            val found = context.findMutants(candidates.expressions, operators, selected.suppressions)
            val skipped = found.undecided.mapNotNull { it.describeSkipped(path, file.fileEntry) }
            FoundInFile(
                file,
                found.mutants.map { DescribedRewrite(context.describe(it, path, file.fileEntry), it.rewrite) },
                found.suppressed.map { context.describe(it, path, file.fileEntry) },
                skipped,
            )
        }
        val ids =
            foundByFile
                .flatMap { it.rewrites }
                .map { it.mutation }
                .distinct()
                .withIndex()
                .associate { (index, mutation) -> mutation to index + 1 }
        foundByFile
            .filter { it.rewrites.isNotEmpty() }
            .forEach { found ->
                val rewrites = found.rewrites.map { IdentifiedRewrite(ids.getValue(it.mutation), it.rewrite) }
                embedMutants(found.file, rewrites, select, pluginContext)
            }

        manifest.parentFile.mkdirs()
        val mutations = ids.map { (mutation, id) -> ManifestEntry(id, mutation) }
        val unmatchedIncludes = sourceFilter.unmatchedIncludes(files.map { (path, _) -> path })
        val skippedMutations = foundByFile.flatMap { it.skipped }.distinct()
        val suppressedMutations = foundByFile.flatMap { it.suppressed }.distinct()
        val content =
            MutationManifest(
                mutations,
                skippedSources.toList(),
                unmatchedIncludes,
                skippedMutations,
                suppressedMutations,
            )
        manifest.writeText(Json.encodeToString(content) + "\n")
    }
}

private class DescribedRewrite(val mutation: Mutation, val rewrite: Rewrite)

private class FoundInFile(
    val file: IrFile,
    val rewrites: List<DescribedRewrite>,
    val suppressed: List<Mutation>,
    val skipped: List<SkippedMutation>,
)

private class SelectedFile(val path: String, val file: IrFile) {
    val source = SourceText(file.normalizedSource())
    private val comments = source.suppressionComments()
    val suppressions = comments.filterIsInstance<Suppression>()
    val invalidSuppressions = comments.filterIsInstance<InvalidSuppression>()
}

private fun IrFileEntry.locationOf(range: SourceRange): CompilerMessageLocation? {
    val start = getLineAndColumnNumbers(range.start)
    return CompilerMessageLocation.create(name, start.line + 1, start.column + 1, null)
}

/** IR offsets count each line break as one character and leave out the byte order mark. */
private fun IrFile.normalizedSource(): String =
    File(fileEntry.name).readText().removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

private fun MutationContext.describe(mutant: Mutant, path: String, entry: IrFileEntry): Mutation {
    val range = mutant.range
    val start = entry.getLineAndColumnNumbers(range.start)
    val end = entry.getLineAndColumnNumbers(range.end)
    return Mutation(
        path,
        start.line + 1,
        start.column + 1,
        end.line + 1,
        end.column + 1,
        mutant.mutatorName,
        source.textOf(range),
        mutant.replacement,
    )
}

private fun IrExpression.describeSkipped(path: String, entry: IrFileEntry): SkippedMutation? {
    // Code generated by another compiler plugin can have no source range, and such code gets no mutants
    if (startOffset !in 0..<endOffset) return null
    val start = entry.getLineAndColumnNumbers(startOffset)
    return SkippedMutation(path, start.line + 1, start.column + 1)
}
