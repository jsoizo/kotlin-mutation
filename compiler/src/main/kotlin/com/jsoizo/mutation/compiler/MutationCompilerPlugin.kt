@file:OptIn(org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi::class)

package com.jsoizo.mutation.compiler

import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CliOptionProcessingException
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey

private const val PLUGIN_ID = "com.jsoizo.kotlin-mutation"
internal val manifestPath = CompilerConfigurationKey.create<File>("Kotlin Mutation manifest path")
internal val sourceRootPath = CompilerConfigurationKey.create<File>("Kotlin Mutation source root")
internal val toolsRootPath = CompilerConfigurationKey.create<File>("Kotlin Mutation tools root")
internal val operatorIds = CompilerConfigurationKey.create<List<String>>("Kotlin Mutation operator ids")
internal val excludedOperatorIds = CompilerConfigurationKey.create<List<String>>("Kotlin Mutation excluded operator ids")
internal val excludedCallPatterns = CompilerConfigurationKey.create<List<String>>("Kotlin Mutation excluded calls")

class MutationCommandLineProcessor : CommandLineProcessor {
    override val pluginId = PLUGIN_ID
    override val pluginOptions = listOf(
        CliOption("manifest", "<absolute path>", "Output path for the mutation manifest", required = true),
        CliOption("sourceRoot", "<absolute path>", "Project directory used to compute relative source paths", required = true),
        CliOption("toolsRoot", "<absolute path>", "Directory of Kotlin Mutation support sources to exclude", required = false),
        CliOption(
            "operator", "<id>", "Mutation operator to use instead of the default ones",
            required = false, allowMultipleOccurrences = true,
        ),
        CliOption(
            "excludedOperator", "<id>", "Mutation operator to leave out",
            required = false, allowMultipleOccurrences = true,
        ),
        CliOption(
            "excludedCall", "<pattern>", "Qualified name of functions whose calls are not removed",
            required = false, allowMultipleOccurrences = true,
        ),
    )

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        val listKey = when (option.optionName) {
            "operator" -> operatorIds
            "excludedOperator" -> excludedOperatorIds
            "excludedCall" -> excludedCallPatterns
            else -> null
        }
        if (listKey != null) {
            configuration.add(listKey, value)
            return
        }
        val key = when (option.optionName) {
            "manifest" -> manifestPath
            "sourceRoot" -> sourceRootPath
            "toolsRoot" -> toolsRootPath
            else -> throw CliOptionProcessingException("Unknown Kotlin Mutation option: ${option.optionName}")
        }
        val file = File(value)
        if (!file.isAbsolute) {
            throw CliOptionProcessingException("Kotlin Mutation ${option.optionName} path must be absolute: $value")
        }
        configuration.put(key, file)
    }
}

class MutationCompilerPluginRegistrar : CompilerPluginRegistrar() {
    override val pluginId = PLUGIN_ID
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val manifest = configuration.get(manifestPath) ?: return
        val sourceRoot = configuration.getNotNull(sourceRootPath)
        val toolsRoot = configuration.get(toolsRootPath)
        val operators = configuration.get(operatorIds)?.map(::operatorWithId) ?: mutationOperators.filter { it.enabledByDefault }
        val excludedOperators = configuration.getList(excludedOperatorIds).map(::operatorWithId)
        val extension = MutationIrExtension(
            manifest, sourceRoot, toolsRoot, operators - excludedOperators,
            excludedCalls = configuration.getList(excludedCallPatterns),
        )
        IrGenerationExtension.registerExtension(extension)
    }
}

private fun operatorWithId(id: String): MutationOperator =
    requireNotNull(mutationOperators.find { it.id == id }) { "Unknown Kotlin Mutation operator: $id" }
