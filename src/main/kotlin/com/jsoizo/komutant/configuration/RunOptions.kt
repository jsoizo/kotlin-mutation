package com.jsoizo.komutant.configuration

import com.jsoizo.komutant.MutationExtension
import com.jsoizo.komutant.MutationPlatform
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion

private const val TARGETS_PROPERTY = "komutant.targets"
private const val BASELINE_TIMEOUT_PROPERTY = "komutant.baselineTimeoutSeconds"
private const val TIMEOUT_PROPERTY = "komutant.timeoutSeconds"
private const val FAIL_FAST_PROPERTY = "komutant.failFast"
private const val FAIL_ON_SURVIVORS_PROPERTY = "komutant.failOnSurvivors"
private const val SELECT_RELEVANT_TESTS_PROPERTY = "komutant.selectRelevantTests"
internal const val DIFF_BASE_PROPERTY = "komutant.diffBase"
private const val DIFF_SCOPE_PROPERTY = "komutant.diffScope"
private const val POSITIVE_SECONDS = "Use a positive number of seconds."

internal data class RunOptions(
    val targets: List<MutationTarget>,
    val skippedPlatforms: Set<MutationPlatform>,
    val policy: RunPolicy,
    val failOnSurvivors: Boolean,
    val selectRelevantTests: Boolean,
    val diffBase: String?,
    val diffScope: DiffScope,
)

internal data class RunPolicy(
    val baselineTimeoutSeconds: Int,
    val fixedMutantTimeoutSeconds: Int?,
    val failFast: Boolean,
)

internal class HostTargets(val available: List<MutationTarget>, val missingAndroidHint: String?)

internal class BuildScriptOptions(
    val platforms: () -> Set<MutationPlatform>,
    val baselineTimeoutSeconds: Int,
    val failFast: Boolean,
    val failOnSurvivors: Boolean,
    val selectRelevantTests: Boolean,
)

/** [find] also returns values from `gradle.properties`, while [commandLineNames] are only the names after `-P`. */
internal class GradleProperties(val commandLineNames: Set<String>, val find: (String) -> String?) {
    fun seconds(name: String): Int? =
        find(name)?.let { value ->
            value.toIntOrNull()?.takeIf { it > 0 } ?: invalid(name, POSITIVE_SECONDS)
        }

    fun boolean(name: String): Boolean? =
        find(name)?.let {
            it.toBooleanStrictOrNull() ?: invalid(name, "Use true or false.")
        }

    fun diffScope(): DiffScope? =
        find(DIFF_SCOPE_PROPERTY)?.let { value ->
            DiffScope.entries.find { it.id == value } ?: invalid(DIFF_SCOPE_PROPERTY, "Use line or file.")
        }

    fun invalid(name: String, expected: String): Nothing =
        throw GradleException("Invalid value for -P$name: ${find(name)}. $expected")
}

internal fun runOptions(project: Project, extension: MutationExtension): RunOptions {
    val kotlinVersion = supportedKotlinVersion(project.getKotlinPluginVersion())
    val testTasks = extension.testTasks.get()
    project.validateTestTaskTargets(testTasks)
    val available = mutationTargets(project, kotlinVersion)
    val options =
        runOptions(
            HostTargets(available, missingAndroidHint = missingAndroidTests(project)),
            BuildScriptOptions(
                platforms = extension.platforms::get,
                baselineTimeoutSeconds = extension.baselineTimeoutSeconds.get(),
                failFast = extension.failFast.get(),
                failOnSurvivors = extension.failOnSurvivors.get(),
                selectRelevantTests = extension.selectRelevantTests.get(),
            ),
            GradleProperties(project.gradle.startParameter.projectProperties.keys) {
                project.providers.gradleProperty(it).orNull
            },
        )
    if (testTasks.isEmpty()) return options
    val defaultTaskOwners =
        available.filterNot { it is MutationTarget.Android && it.createHostTest }.associate { it.testTask to it.name }
    return options.copy(
        targets =
            options.targets.map { target ->
                testTasks[target.name]?.let { target.selectTestTask(project, it, defaultTaskOwners[it]) } ?: target
            },
    )
}

internal fun runOptions(host: HostTargets, buildScript: BuildScriptOptions, properties: GradleProperties): RunOptions {
    val available = host.available

    fun withAndroidHint(message: String, androidRequested: Boolean): String =
        listOfNotNull(message, host.missingAndroidHint.takeIf { androidRequested }).joinToString(" ")

    val known =
        setOf(
            TARGETS_PROPERTY,
            BASELINE_TIMEOUT_PROPERTY,
            TIMEOUT_PROPERTY,
            FAIL_FAST_PROPERTY,
            FAIL_ON_SURVIVORS_PROPERTY,
            DIFF_BASE_PROPERTY,
            DIFF_SCOPE_PROPERTY,
            SELECT_RELEVANT_TESTS_PROPERTY,
        )
    val unknown = properties.commandLineNames.filter { it.startsWith("komutant.") } - known
    if (unknown.isNotEmpty()) throw GradleException("Unknown options: $unknown. Available options: $known")

    val selection = properties.find(TARGETS_PROPERTY)?.split(',')?.map(String::trim)
    val platforms = if (selection == null) buildScript.platforms() else emptySet()
    if (available.isEmpty() && platforms.isEmpty()) {
        throw GradleException(
            withAndroidHint("No supported mutation target can run on this host.", androidRequested = true),
        )
    }
    val targets =
        when {
            selection != null -> {
                val names = available.map { it.name }
                if (!names.containsAll(selection)) {
                    properties.invalid(
                        TARGETS_PROPERTY,
                        withAndroidHint("Available targets: $names.", androidRequested = ANDROID_TARGET in selection),
                    )
                }
                available.filter { it.name in selection }
            }
            platforms.isEmpty() -> available
            else ->
                available
                    .filter { it.platform in platforms }
                    .ifEmpty {
                        val availableTargets = available.map { "${it.name} (${it.platform})" }
                        throw GradleException(
                            withAndroidHint(
                                "No runnable mutation targets match komutant.platforms ${platforms.sorted()}. Available targets: $availableTargets.",
                                androidRequested = MutationPlatform.ANDROID in platforms,
                            ),
                        )
                    }
        }

    return RunOptions(
        targets = targets,
        skippedPlatforms = platforms - targets.map { it.platform }.toSet(),
        policy =
            RunPolicy(
                baselineTimeoutSeconds =
                    properties.seconds(BASELINE_TIMEOUT_PROPERTY)
                        ?: buildScript.baselineTimeoutSeconds.takeIf { it > 0 }
                        ?: throw GradleException(
                            "Invalid value for baselineTimeoutSeconds in the komutant block: ${buildScript.baselineTimeoutSeconds}. " +
                                POSITIVE_SECONDS,
                        ),
                fixedMutantTimeoutSeconds = properties.seconds(TIMEOUT_PROPERTY),
                failFast = properties.boolean(FAIL_FAST_PROPERTY) ?: buildScript.failFast,
            ),
        failOnSurvivors = properties.boolean(FAIL_ON_SURVIVORS_PROPERTY) ?: buildScript.failOnSurvivors,
        selectRelevantTests = properties.boolean(SELECT_RELEVANT_TESTS_PROPERTY) ?: buildScript.selectRelevantTests,
        diffBase = properties.find(DIFF_BASE_PROPERTY),
        diffScope = properties.diffScope() ?: DiffScope.LINE,
    )
}
