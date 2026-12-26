package com.jsoizo.mutation.compiler

import com.jsoizo.mutation.contract.ManifestEntry
import com.jsoizo.mutation.contract.Mutation
import com.jsoizo.mutation.contract.MutationManifest
import java.io.File
import kotlinx.serialization.json.Json
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.IrFileEntry
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.FqName

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class MutationIrExtension(
    private val manifest: File,
    sourceRoot: File,
    buildRoot: File,
    private val operators: List<MutantFinder>,
    private val skipsRequiredCode: Boolean = true,
    excludedCalls: List<String> = emptyList(),
) : IrGenerationExtension {
    private val sourceRoot = sourceRoot.canonicalFile.toPath()
    private val buildRoot = buildRoot.canonicalFile.toPath()
    private val excludedCalls = excludedCalls.map { pattern -> pattern.split('*').joinToString(".*", transform = Regex::escape).toRegex() }

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val builtIns = pluginContext.irBuiltIns
        val select by lazy {
            val name = FqName("com.jsoizo.mutation.runtime.select")
            moduleFragment.files.asSequence()
                .flatMap { it.declarations }
                .filterIsInstance<IrSimpleFunction>()
                .singleOrNull { function ->
                    function.fqNameWhenAvailable == name && function.returnType == builtIns.booleanType &&
                        function.parameters.singleOrNull()?.type == builtIns.intType
                }?.symbol ?: error("Kotlin Mutation requires a top-level com.jsoizo.mutation.runtime.select(Int): Boolean")
        }

        val skippedSources = sortedSetOf<String>()
        val files = moduleFragment.files.mapNotNull { file ->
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
        }.sortedBy { (path, _) -> path }

        val mutantsByFile = files.map { (path, file) ->
            val candidates = file.mutationCandidateExpressions()
            val context = MutationContext(
                file.normalizedSource(),
                builtIns,
                candidates.parents,
                // The replacement of the deprecated function does not exist in Kotlin 2.3.10
                pluginContext::referenceFunctions,
                skipsRequiredCode,
                excludedCalls,
            )
            file to context.findMutants(candidates.expressions, operators).map { it to context.describe(it, path, file.fileEntry) }
        }
        val ids = mutantsByFile.flatMap { (_, mutants) -> mutants.map { (_, mutation) -> mutation } }.distinct()
            .withIndex().associate { (index, mutation) -> mutation to index + 1 }
        mutantsByFile.filter { (_, mutants) -> mutants.isNotEmpty() }.forEach { (file, mutants) ->
            val mutantsByTarget = mutants.groupBy(
                { (found, _) -> found.target },
                { (found, mutation) -> IdentifiedMutant(ids.getValue(mutation), found.mutant) },
            )
            embedMutants(file, mutantsByTarget, select, pluginContext)
        }

        manifest.parentFile.mkdirs()
        val mutations = ids.map { (mutation, id) -> ManifestEntry(id, mutation) }
        manifest.writeText(Json.encodeToString(MutationManifest(mutations, skippedSources.toList())) + "\n")
    }
}

/** IR offsets count each line break as one character and leave out the byte order mark. */
private fun IrFile.normalizedSource(): String =
    File(fileEntry.name).readText().removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

private fun MutationContext.describe(found: FoundMutant, path: String, entry: IrFileEntry): Mutation {
    val range = found.mutant.range
    val start = entry.getLineAndColumnNumbers(range.start)
    val end = entry.getLineAndColumnNumbers(range.end)
    return Mutation(
        path, start.line + 1, start.column + 1, end.line + 1, end.column + 1,
        found.mutant.mutatorName, textOf(range), found.mutant.replacement,
    )
}
