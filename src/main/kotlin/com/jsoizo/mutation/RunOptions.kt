package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.Project

private const val TARGETS_PROPERTY = "mutation.targets"
private const val TIMEOUT_PROPERTY = "mutation.timeoutSeconds"

internal data class RunOptions(val targets: List<MutationTarget>, val timeoutSeconds: Int?, val failFast: Boolean)

internal fun runOptions(project: Project, extension: MutationExtension): RunOptions = runOptions(
    mutationTargets(project), project.gradle.startParameter.projectProperties.keys, extension.failFast.get(),
) { project.providers.gradleProperty(it).orNull }

/** [property] also returns values from `gradle.properties`, while [commandLineNames] are only the names after `-P`. */
internal fun runOptions(
    available: List<MutationTarget>,
    commandLineNames: Set<String>,
    failFastByDefault: Boolean,
    property: (String) -> String?,
): RunOptions {
    fun invalid(name: String, expected: String): Nothing =
        throw GradleException("Invalid value for -P$name: ${property(name)}. $expected")

    val known = setOf(TARGETS_PROPERTY, TIMEOUT_PROPERTY, FAIL_FAST_PROPERTY)
    val unknown = commandLineNames.filter { it.startsWith("mutation.") } - known
    if (unknown.isNotEmpty()) throw GradleException("Unknown options: $unknown. Available options: $known")

    if (available.isEmpty()) throw GradleException("No jvm or macosArm64 target can be tested on this host.")
    val names = available.map { it.name }
    val selection = property(TARGETS_PROPERTY)?.split(',')?.map(String::trim)
    if (selection != null && !names.containsAll(selection)) invalid(TARGETS_PROPERTY, "Available targets: $names")

    return RunOptions(
        targets = available.filter { selection == null || it.name in selection },
        timeoutSeconds = property(TIMEOUT_PROPERTY)?.let {
            it.toIntOrNull()?.takeIf { seconds -> seconds > 0 } ?: invalid(TIMEOUT_PROPERTY, "Use a positive number of seconds.")
        },
        failFast = property(FAIL_FAST_PROPERTY)?.let {
            it.toBooleanStrictOrNull() ?: invalid(FAIL_FAST_PROPERTY, "Use true or false.")
        } ?: failFastByDefault,
    )
}
