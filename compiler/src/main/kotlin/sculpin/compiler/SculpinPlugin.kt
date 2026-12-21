@file:OptIn(org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi::class)

package sculpin.compiler

import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CliOptionProcessingException
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey

private const val SCULPIN_PLUGIN_ID = "sculpin"
private val manifestPath = CompilerConfigurationKey.create<File>("Sculpin manifest path")
private val sourceRootPath = CompilerConfigurationKey.create<File>("Sculpin source root")
private val toolsRootPath = CompilerConfigurationKey.create<File>("Sculpin tools root")

class SculpinCommandLineProcessor : CommandLineProcessor {
    override val pluginId = SCULPIN_PLUGIN_ID
    override val pluginOptions = listOf(
        CliOption("manifest", "<absolute path>", "Output path for the mutation manifest", required = true),
        CliOption("sourceRoot", "<absolute path>", "Project directory used to compute relative source paths", required = true),
        CliOption("toolsRoot", "<absolute path>", "Directory of Sculpin support sources to exclude", required = false),
    )

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        val key = when (option.optionName) {
            "manifest" -> manifestPath
            "sourceRoot" -> sourceRootPath
            "toolsRoot" -> toolsRootPath
            else -> throw CliOptionProcessingException("Unknown Sculpin option: ${option.optionName}")
        }
        val file = File(value)
        if (!file.isAbsolute) {
            throw CliOptionProcessingException("Sculpin ${option.optionName} path must be absolute: $value")
        }
        configuration.put(key, file)
    }
}

class SculpinCompilerPluginRegistrar : CompilerPluginRegistrar() {
    override val pluginId = SCULPIN_PLUGIN_ID
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val manifest = configuration.get(manifestPath) ?: return
        val sourceRoot = configuration.getNotNull(sourceRootPath)
        val toolsRoot = configuration.get(toolsRootPath)
        IrGenerationExtension.registerExtension(BoundaryMutation(manifest, sourceRoot, toolsRoot))
    }
}
