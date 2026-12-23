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

class MutationCommandLineProcessor : CommandLineProcessor {
    override val pluginId = PLUGIN_ID
    override val pluginOptions = listOf(
        CliOption("manifest", "<absolute path>", "Output path for the mutation manifest", required = true),
        CliOption("sourceRoot", "<absolute path>", "Project directory used to compute relative source paths", required = true),
        CliOption("toolsRoot", "<absolute path>", "Directory of Kotlin Mutation support sources to exclude", required = false),
    )

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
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
        IrGenerationExtension.registerExtension(MutationIrExtension(manifest, sourceRoot, toolsRoot))
    }
}
