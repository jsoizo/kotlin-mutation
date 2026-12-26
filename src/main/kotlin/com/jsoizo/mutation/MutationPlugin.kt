package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import java.util.Properties

private val compilerPublication by lazy {
    Properties().apply {
        checkNotNull(MutationPlugin::class.java.getResourceAsStream("compiler.properties")).use(::load)
    }
}

internal fun compilerCoordinates(version: String): String {
    val line = version.substringBeforeLast('.')
    if (!Regex("""\d+\.\d+\.\d+""").matches(version) ||
        line !in compilerPublication.getProperty("kotlinLines").split(',')
    ) {
        throw GradleException("Unsupported Kotlin version $version. Use a stable release from a supported Kotlin minor version.")
    }
    val group = compilerPublication.getProperty("group")
    val release = compilerPublication.getProperty("version")
    return "$group:kotlin-mutation-compiler-$line:$release"
}

internal fun compilerPlugin(project: Project): FileCollection {
    val dependency = project.dependencies.create(compilerCoordinates(project.getKotlinPluginVersion()))
    return project.configurations.detachedConfiguration(dependency).apply { isTransitive = false }
}

internal const val BUILD_TASK = "buildMutationTests"

internal abstract class MutationRunSlot : BuildService<BuildServiceParameters.None>

class MutationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("mutation", MutationExtension::class.java)
        // A value added after the compile or test task was configured would be ignored
        listOf(extension.excludedTests, extension.excludedOperators, extension.excludedCalls).forEach { it.finalizeValueOnRead() }
        extension.failFast.convention(false)
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            val worker = project.findProperty(WORKER_PROPERTY)
            if (worker == project.path) project.afterEvaluate { configureWorker(project, extension) }
            // Runs of different modules build shared dependencies in the same directories
            val slot = project.gradle.sharedServices.registerIfAbsent("kotlinMutationRun", MutationRunSlot::class.java) {
                it.maxParallelUsages.set(1)
            }
            project.tasks.register("testMutant") { task ->
                task.group = "verification"
                task.description = "Run mutation testing on the supported targets (JVM and macOS Arm64)."
                task.notCompatibleWithConfigurationCache("Starts separate Gradle test builds")
                task.usesService(slot)
                // Build scripts can refer to this task, so worker builds need it too
                task.enabled = worker == null
                task.doLast { runMutations(project, extension) }
            }
        }
    }

    private fun runMutations(project: Project, extension: MutationExtension) {
        val output = project.layout.buildDirectory.dir("mutation").get().asFile
        MutationReport.delete(output)
        val version = project.getKotlinPluginVersion()
        project.logger.lifecycle("Kotlin $version: using ${compilerCoordinates(version)}")
        val options = runOptions(project, extension)
        // A worker build would report a missing repository only in its log
        compilerPlugin(project).files
        val daemon = with(project.providers) { systemProperty("org.gradle.daemon").orElse(gradleProperty("org.gradle.daemon")) }.orNull
        val invocation = GradleInvocation(
            gradleHome = checkNotNull(project.gradle.gradleHomeDir),
            project = project,
            output = output,
            daemonEnabled = daemon == null || daemon.toBoolean(),
        )
        val results = options.targets.fold(emptyMap<String, TargetResult>()) { finished, mutationTarget ->
            val target = mutationTarget.name
            val result = MutationRunner(
                target, output.resolve("work"), output, invocation.commandFor(mutationTarget),
                project.absoluteProjectPath(BUILD_TASK), project.absoluteProjectPath(mutationTarget.testTask),
                options.timeoutSeconds, options.failFast,
            ).run()
            project.logger.lifecycle(result.headline(target))
            if (result is TargetResult.ManifestLoaded) {
                result.mutants.forEach { (_, mutation, verdict) ->
                    project.logger.lifecycle("$target ${mutation.file}:${mutation.line}:${mutation.column} ${verdict.status}")
                }
            }
            result.warnings(target).forEach(project.logger::warn)
            val targets = finished + (target to result)
            // Written after every target, so that an error in a later target does not lose the results
            MutationReport.write(
                output,
                project.projectDir,
                targets,
                excludedTests = extension.excludedTests.get().sorted(),
                excludedOperators = extension.excludedOperators.get().sorted().map { it.id },
                excludedCalls = extension.excludedCalls.get().sorted(),
            )
            targets
        }
        project.logger.lifecycle("Mutation report: ${output.resolve("report.html").toURI()}")
        if (results.values.any { it.failed }) {
            throw GradleException("Mutation testing failed. See $output/report.json")
        }
    }
}
