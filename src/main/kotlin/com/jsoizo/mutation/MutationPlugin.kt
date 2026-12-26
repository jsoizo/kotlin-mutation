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
        val version = project.getKotlinPluginVersion()
        project.logger.lifecycle("Kotlin $version: using ${compilerCoordinates(version)}")
        // A worker build would report a missing repository only in its log
        compilerPlugin(project).files
        val available = mutationTargets(project)
        val selection = project.providers.gradleProperty("mutation.targets").orNull
            ?.split(',')?.map(String::trim)?.distinct()
        val names = available.map { it.name }
        require(available.isNotEmpty()) { "No jvm or macosArm64 target can be tested on this host." }
        require(selection == null || names.containsAll(selection)) {
            "Invalid -Pmutation.targets value. Available targets: $names"
        }
        val targets = available.filter { selection == null || it.name in selection }
        val timeout = project.providers.gradleProperty("mutation.timeoutSeconds").orNull?.toInt()
        require(timeout == null || timeout > 0) { "mutation.timeoutSeconds must be positive" }
        val failFast = project.providers.gradleProperty(FAIL_FAST_PROPERTY).orNull
            ?.let { requireNotNull(it.toBooleanStrictOrNull()) { "$FAIL_FAST_PROPERTY must be true or false" } }
            ?: extension.failFast.get()
        val output = project.layout.buildDirectory.dir("mutation").get().asFile
        val daemon = with(project.providers) { systemProperty("org.gradle.daemon").orElse(gradleProperty("org.gradle.daemon")) }.orNull
        val invocation = GradleInvocation(
            gradleHome = checkNotNull(project.gradle.gradleHomeDir),
            rootDir = project.rootDir,
            output = output,
            workerPath = project.path,
            start = project.gradle.startParameter,
            daemonEnabled = daemon == null || daemon.toBoolean(),
        )
        val work = output.resolve("work")
        var failed = false
        val reportTargets = targets.associate { mutationTarget ->
            val target = mutationTarget.name
            val result = MutationRunner(
                target, work, output, invocation.commandFor(mutationTarget),
                project.absoluteProjectPath(BUILD_TASK), project.absoluteProjectPath(mutationTarget.testTask), timeout, failFast,
            ).run()
            val report = result.toReport()
            report.skippedSources.forEach { path ->
                project.logger.warn(
                    "Mutation testing skipped $target source $path because it resolves outside the module directory.",
                )
            }
            project.logger.lifecycle(report.headline(target))
            report.mutants.forEach {
                project.logger.lifecycle("$target ${it.file}:${it.line}:${it.column} ${it.status}")
            }
            failed = failed || result.failed
            target to report
        }
        MutationReport.write(
            output,
            project.projectDir,
            reportTargets,
            excludedTests = extension.excludedTests.get().sorted(),
            excludedOperators = extension.excludedOperators.get().sorted().map { it.id },
            excludedCalls = extension.excludedCalls.get().sorted(),
        )
        project.logger.lifecycle("Mutation report: ${output.resolve("report.html").toURI()}")
        if (failed) {
            throw GradleException("Mutation testing failed. See $output/report.json")
        }
    }
}
