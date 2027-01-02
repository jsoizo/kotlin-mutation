package com.jsoizo.komutant

import com.jsoizo.komutant.configuration.KOTLIN_MULTIPLATFORM_PLUGIN
import com.jsoizo.komutant.configuration.MutationFilters
import com.jsoizo.komutant.configuration.MutationTarget
import com.jsoizo.komutant.configuration.RunOptions
import com.jsoizo.komutant.configuration.SourceDiff
import com.jsoizo.komutant.configuration.compilerCoordinates
import com.jsoizo.komutant.configuration.compilerPlugin
import com.jsoizo.komutant.configuration.configureAndroidHostTests
import com.jsoizo.komutant.configuration.missingAndroidTests
import com.jsoizo.komutant.configuration.resolveFilters
import com.jsoizo.komutant.configuration.runOptions
import com.jsoizo.komutant.configuration.sourceDiff
import com.jsoizo.komutant.execution.GradleInvocation
import com.jsoizo.komutant.execution.MutationRunner
import com.jsoizo.komutant.protocol.OUTPUT_DIRECTORY
import com.jsoizo.komutant.protocol.WorkerInvocation
import com.jsoizo.komutant.protocol.workerInvocation
import com.jsoizo.komutant.report.MutationPlan
import com.jsoizo.komutant.report.MutationReport
import com.jsoizo.komutant.report.consoleLines
import com.jsoizo.komutant.report.rejectSymbolicLink
import com.jsoizo.komutant.report.summary
import com.jsoizo.komutant.report.unmatchedIncludesWarning
import com.jsoizo.komutant.report.warnings
import com.jsoizo.komutant.result.MutantOutcome
import com.jsoizo.komutant.result.TargetOutcome
import com.jsoizo.komutant.result.TargetResult
import com.jsoizo.komutant.worker.configureWorker
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion

private fun resolveCompilerPluginBeforeWorkerBuild(project: Project) {
    compilerPlugin(project).files
}

internal abstract class MutationRunSlot : BuildService<BuildServiceParameters.None>

public class MutationPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val extension = project.extensions.create("komutant", MutationExtension::class.java)
        listOf(
                extension.platforms,
                extension.testTasks,
                extension.includedFiles,
                extension.excludedFiles,
                extension.excludedTests,
                extension.includedOperators,
                extension.excludedOperators,
                extension.excludedCalls,
            )
            .forEach { it.finalizeValueOnRead() }
        extension.enableAndroidHostTests.convention(false)
        extension.failFast.convention(false)
        extension.selectRelevantTests.convention(false)
        extension.failOnSurvivors.convention(false)
        extension.baselineTimeoutSeconds.convention(900)
        val worker = workerInvocation(project)
        if (worker != null && worker.mutates(project)) {
            val target = worker.configuration.settings.target
            if (target is MutationTarget.Android && target.createHostTest) configureAndroidHostTests(project)
        }
        for (kotlinPlugin in listOf(KOTLIN_MULTIPLATFORM_PLUGIN, "org.jetbrains.kotlin.jvm")) {
            project.pluginManager.withPlugin(kotlinPlugin) { registerTasks(project, extension, worker) }
        }
    }

    private fun registerTasks(project: Project, extension: MutationExtension, worker: WorkerInvocation?) {
        if (worker != null && worker.mutates(project)) project.afterEvaluate { configureWorker(project, worker) }
        val slot =
            project.gradle.sharedServices.registerIfAbsent("kotlinMutationRun", MutationRunSlot::class.java) {
                it.maxParallelUsages.set(1)
            }
        fun register(name: String, description: String, action: () -> Unit) =
            project.tasks.register(name) { task ->
                task.group = "verification"
                task.description = description
                task.notCompatibleWithConfigurationCache("Starts separate Gradle test builds")
                task.usesService(slot)
                task.enabled = worker == null
                task.doLast { action() }
            }
        register("testMutant", "Run mutation testing on the selected targets.") {
            runMutations(project, extension)
        }
        register("planMutant", "Show how many mutants testMutant would run in each file, and the slowest tests.") {
            planMutations(project, extension)
        }
    }

    private fun runMutations(project: Project, extension: MutationExtension) {
        val output = mutationOutput(project)
        MutationReport.delete(output)
        val options = runOptions(project, extension)
        val results =
            runTargets(
                project,
                extension,
                options,
                output,
                MutationRunner::run,
                describe = { target, result -> result.consoleLines(target, output) },
                save = { targets, requestedTargets, filters, diff ->
                    MutationReport.write(output, project.projectDir, targets, requestedTargets, filters, diff)
                },
            )
        project.logger.lifecycle("Mutation report: ${output.resolve("report.html").toURI()}")
        if (results.any { it.failed }) throw GradleException("Mutation testing failed. See $output/report.json")
        if (
            options.failOnSurvivors &&
                results.any { result ->
                    result is TargetResult.ManifestLoaded && result.mutants.any { it.outcome is MutantOutcome.Survived }
                }
        ) {
            throw GradleException("Mutation testing found surviving mutants. See $output/report.json")
        }
    }

    private fun planMutations(project: Project, extension: MutationExtension) {
        val output = mutationOutput(project)
        rejectSymbolicLink(output.toPath(), "plan")
        val logs = output.resolve(MutationPlan.LOG_DIRECTORY)
        rejectSymbolicLink(logs.toPath(), "plan logs")
        MutationPlan.delete(output)
        val plans =
            runTargets(
                project,
                extension,
                runOptions(project, extension),
                logs,
                MutationRunner::plan,
                describe = { target, plan -> plan.consoleLines(target, logs) },
                save = { targets, requestedTargets, _, diff ->
                    MutationPlan.write(output, targets, requestedTargets, diff)
                },
            )
        if (plans.any { it.failed }) throw GradleException("Could not plan the mutation run. See the logs in $logs")
    }

    private fun mutationOutput(project: Project): File =
        project.layout.buildDirectory.dir(OUTPUT_DIRECTORY).get().asFile

    private fun <T : TargetOutcome> runTargets(
        project: Project,
        extension: MutationExtension,
        options: RunOptions,
        logs: File,
        evaluate: (MutationRunner) -> T,
        describe: (target: String, T) -> List<String>,
        save: (targets: Map<String, T>, requestedTargets: List<String>, MutationFilters, SourceDiff?) -> Unit,
    ): Collection<T> {
        val version = project.getKotlinPluginVersion()
        project.logger.lifecycle("Kotlin $version: using ${compilerCoordinates(version)}")
        val filters = extension.resolveFilters()
        if (options.skippedPlatforms.isNotEmpty()) {
            val hint = missingAndroidTests(project).takeIf { MutationPlatform.ANDROID in options.skippedPlatforms }
            project.logger.warn(
                "Skipping mutation platforms with no runnable target: ${options.skippedPlatforms.sorted()}" +
                    hint?.let { ". $it" }.orEmpty(),
            )
        }
        val requestedTargets = options.targets.map { it.name }
        val diff = options.diffBase?.let { sourceDiff(project, it, options.diffScope) }
        if (diff != null && diff.changedLines.isEmpty()) {
            save(emptyMap(), requestedTargets, filters, diff)
            project.logger.lifecycle(diff.summary(emptyList()))
            return emptyList()
        }
        resolveCompilerPluginBeforeWorkerBuild(project)
        val daemon =
            with(project.providers) { systemProperty("org.gradle.daemon").orElse(gradleProperty("org.gradle.daemon")) }
                .orNull
        val output = mutationOutput(project)
        val invocation =
            GradleInvocation(
                gradleHome = checkNotNull(project.gradle.gradleHomeDir),
                project = project,
                output = output,
                filters = filters,
                selectRelevantTests = options.selectRelevantTests,
                daemonEnabled = daemon == null || daemon.toBoolean(),
            )
        val outcomes =
            options.targets.fold(emptyMap<String, T>()) { finished, mutationTarget ->
                val target = mutationTarget.name
                val runner =
                    MutationRunner(
                        invocation.commandFor(mutationTarget),
                        instrumentedBuild = output.resolve("work"),
                        output = logs,
                        options.policy,
                        diff?.changedLines,
                    )
                val outcome = evaluate(runner)
                describe(target, outcome).forEach { project.logger.lifecycle(it) }
                outcome.warnings(target).forEach(project.logger::warn)
                val targets = finished + (target to outcome)
                save(targets, requestedTargets, filters, diff)
                targets
            }
        outcomes.values.unmatchedIncludesWarning()?.let(project.logger::warn)
        diff?.let { project.logger.lifecycle(it.summary(outcomes.values)) }
        return outcomes.values
    }
}
