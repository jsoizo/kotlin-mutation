package com.jsoizo.mutation.compiler

import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.FqName

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class MutationIrExtension(
    private val manifest: File,
    sourceRoot: File,
    toolsRoot: File?,
) : IrGenerationExtension {
    private val sourceRoot = sourceRoot.canonicalFile.toPath()
    private val toolsRoot = toolsRoot?.canonicalFile?.toPath()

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
                toolsRoot?.let(path::startsWith) == true || !source.isFile -> null
                !path.startsWith(sourceRoot) -> {
                    skippedSources += sourceRoot.relativize(path).toFile().invariantSeparatorsPath
                    null
                }
                else -> sourceRoot.relativize(path).toFile().invariantSeparatorsPath to file
            }
        }.sortedBy { (path, _) -> path }

        val comparisons = files.map { (path, file) -> file to findBoundaryComparisons(path, file, builtIns) }
        val mutations = comparisons.flatMap { (_, found) -> found.map { it.mutation } }.distinct()
        val ids = mutations.withIndex().associate { (index, mutation) -> mutation to index + 1 }
        comparisons.filter { (_, found) -> found.isNotEmpty() }.forEach { (file, found) ->
            embedBoundaryMutations(file, found.associate { it.call to ids.getValue(it.mutation) }, select, pluginContext)
        }

        writeMutationManifest(manifest, ids, skippedSources)
    }
}
