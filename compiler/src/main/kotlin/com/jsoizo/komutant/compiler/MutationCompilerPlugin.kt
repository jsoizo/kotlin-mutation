@file:OptIn(org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi::class)

package com.jsoizo.komutant.compiler

import com.jsoizo.komutant.MutationOperator
import com.jsoizo.komutant.contract.COMPILER_PLUGIN_ID
import com.jsoizo.komutant.contract.CompilerOption
import java.io.File
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.CliOptionProcessingException
import org.jetbrains.kotlin.compiler.plugin.CommandLineProcessor
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey

internal val manifestPath = CompilerConfigurationKey.create<File>("Komutant manifest path")
internal val sourceRootPath = CompilerConfigurationKey.create<File>("Komutant source root")
internal val buildRootPath = CompilerConfigurationKey.create<File>("Komutant build root")
internal val selectedOperators = CompilerConfigurationKey.create<List<MutationOperator>>("Komutant mutation operators")
internal val excludedOperators =
    CompilerConfigurationKey.create<List<MutationOperator>>("Komutant excluded mutation operators")
internal val excludedCallPatterns = CompilerConfigurationKey.create<List<String>>("Komutant excluded calls")
internal val includedFilePatterns = CompilerConfigurationKey.create<List<String>>("Komutant included files")
internal val excludedFilePatterns = CompilerConfigurationKey.create<List<String>>("Komutant excluded files")
internal val testScopeEnabled = CompilerConfigurationKey.create<Boolean>("Komutant test scope")

internal val CompilerConfiguration.compilerMessages: MessageCollector
    // Kotlin 2.4 and later require an opt-in to an annotation that does not exist in Kotlin 2.3
    @Suppress("OPT_IN_USAGE_ERROR") get() = getNotNull(CommonConfigurationKeys.MESSAGE_COLLECTOR_KEY)

class MutationCommandLineProcessor : CommandLineProcessor {
    private val options =
        CompilerOption.entries.associateBy {
            CliOption(it.optionName, it.valueDescription, it.description, it.required, it.repeatable)
        }
    override val pluginId = COMPILER_PLUGIN_ID
    override val pluginOptions = options.keys

    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) =
        process(options.getValue(option as CliOption), CompilerOption.unescape(value), configuration)

    private fun process(option: CompilerOption, value: String, configuration: CompilerConfiguration) {
        fun path(): File =
            File(value).also {
                if (!it.isAbsolute)
                    throw CliOptionProcessingException("Komutant ${option.optionName} path must be absolute: $value")
            }

        fun operator(): MutationOperator =
            MutationOperator.fromId(value)
                ?: throw CliOptionProcessingException("Unknown Komutant mutation operator: $value")

        when (option) {
            CompilerOption.MANIFEST -> configuration.put(manifestPath, path())
            CompilerOption.SOURCE_ROOT -> configuration.put(sourceRootPath, path())
            CompilerOption.BUILD_ROOT -> configuration.put(buildRootPath, path())
            CompilerOption.OPERATOR -> configuration.add(selectedOperators, operator())
            CompilerOption.EXCLUDED_OPERATOR -> configuration.add(excludedOperators, operator())
            CompilerOption.EXCLUDED_CALL -> configuration.add(excludedCallPatterns, value)
            CompilerOption.INCLUDED_FILE -> configuration.add(includedFilePatterns, value)
            CompilerOption.EXCLUDED_FILE -> configuration.add(excludedFilePatterns, value)
            CompilerOption.TEST_SCOPE -> configuration.put(testScopeEnabled, value.toBooleanStrictOrNull() == true)
        }
    }
}

class MutationCompilerPluginRegistrar : CompilerPluginRegistrar() {
    override val pluginId = COMPILER_PLUGIN_ID
    override val supportsK2 = true

    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        val testScope = configuration.get(testScopeEnabled) == true
        if (testScope) {
            IrGenerationExtension.registerExtension(TestScopeIrExtension())
            return
        }

        val operators = configuration.get(selectedOperators) ?: MutationOperator.entries
        val extension =
            MutationIrExtension(
                configuration.getNotNull(manifestPath),
                configuration.getNotNull(sourceRootPath),
                configuration.getNotNull(buildRootPath),
                (operators - configuration.getList(excludedOperators).toSet()).map { it.finder },
                configuration.compilerMessages,
                excludedCalls = configuration.getList(excludedCallPatterns),
                sourceFilter =
                    SourceFilter(
                        configuration.getList(includedFilePatterns),
                        configuration.getList(excludedFilePatterns),
                    ),
            )
        IrGenerationExtension.registerExtension(extension)
    }
}
