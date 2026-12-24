package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion

internal fun compilerResource(version: String): String {
    val line = version.substringBeforeLast('.')
    val resource = "compiler-$line.jar"
    if (!Regex("""\d+\.\d+\.\d+""").matches(version) ||
        MutationPlugin::class.java.getResource("/com/jsoizo/mutation/$resource") == null
    ) {
        throw GradleException("Unsupported Kotlin version $version. Use a stable release from a supported Kotlin minor version.")
    }
    return resource
}

internal const val BUILD_TASK = "buildMutationTests"

internal abstract class MutationRunSlot : BuildService<BuildServiceParameters.None>

class MutationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            val worker = project.findProperty(WORKER_PROPERTY)
            if (worker == project.path) project.afterEvaluate { configureWorker(project) }
            // Runs of different modules build shared dependencies in the same directories
            val slot = project.gradle.sharedServices.registerIfAbsent("kotlinMutationRun", MutationRunSlot::class.java) {
                it.maxParallelUsages.set(1)
            }
            project.tasks.register("testMutant") { task ->
                task.group = "verification"
                task.description = "Run boundary mutation tests on supported KMP targets."
                task.notCompatibleWithConfigurationCache("Starts separate Gradle test builds")
                task.usesService(slot)
                // Build scripts can refer to this task, so worker builds need it too
                task.enabled = worker == null
                task.doLast { runMutations(project) }
            }
        }
    }

    private fun runMutations(project: Project) {
        val version = project.getKotlinPluginVersion()
        project.logger.lifecycle("Kotlin $version: using ${compilerResource(version)}")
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
        val requestedWorkers = project.providers.gradleProperty("mutation.workers").orNull?.toInt() ?: 1
        require(requestedWorkers > 0) { "mutation.workers must be positive" }
        // Every Gradle build with its own project cache compiles them again, into the same directories
        val sharesBuilds = project.gradle.includedBuilds.isNotEmpty() || project.rootDir.resolve("buildSrc").exists()
        if (sharesBuilds && requestedWorkers > 1) {
            project.logger.warn("Using 1 worker, because mutation.workers does not support buildSrc and included builds.")
        }
        val workers = if (sharesBuilds) 1 else requestedWorkers
        val output = project.layout.buildDirectory.dir("mutation").get().asFile
        val daemon = with(project.providers) { systemProperty("org.gradle.daemon").orElse(gradleProperty("org.gradle.daemon")) }.orNull
        val invocation = GradleInvocation(
            gradleHome = checkNotNull(project.gradle.gradleHomeDir),
            rootDir = project.rootDir,
            workerPath = project.path,
            start = project.gradle.startParameter,
            daemonEnabled = daemon == null || daemon.toBoolean(),
        )
        val work = output.resolve("work")
        var failed = false
        val reportTargets = targets.associate { mutationTarget ->
            val target = mutationTarget.name
            val result = MutationRunner(
                target, work, output, { cache, testRun -> invocation.commandFor(mutationTarget, cache, testRun) },
                project.absoluteProjectPath(BUILD_TASK), project.absoluteProjectPath(mutationTarget.testTask), timeout, workers,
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
        MutationReport.write(output, project.projectDir, reportTargets)
        project.logger.lifecycle("Mutation report: ${output.resolve("report.html").toURI()}")
        if (failed) {
            throw GradleException("Mutation testing failed. See $output/report.json")
        }
    }
}
