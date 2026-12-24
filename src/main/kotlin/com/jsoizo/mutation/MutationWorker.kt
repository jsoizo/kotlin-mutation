package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.internal.testing.KotlinTestRunnerListener
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.io.File
import java.nio.file.Path
import kotlin.io.path.writeText

internal fun configureWorker(project: Project) {
    val compilerJar = compilerResource(project.getKotlinPluginVersion())
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val target = mutationTarget.name
    val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
    project.layout.buildDirectory.set(work)
    daemonPidFile(Path.of(project.property(HITS_PROPERTY).toString())).writeText(ProcessHandle.current().pid().toString())
    val tools = work.resolve("tools/$target")
    val runtime = tools.resolve("runtime")
    val prepare = project.tasks.register("prepareMutationTools") { task ->
        task.inputs.property("target", target)
        task.inputs.property("compilerJar", compilerJar)
        task.outputs.dir(tools)
        task.doLast {
            extract(compilerJar, tools.resolve("compiler.jar"))
            extract("common.kt", runtime.resolve("Select.kt"))
            extract(mutationTarget.runtime.source, runtime.resolve("Env.kt"))
        }
    }
    val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
    val compilation = kotlin.targets.getByName(target).compilations.getByName("main")
    // commonMain would also expose the runtime to compilations of other targets
    compilation.defaultSourceSet.kotlin.srcDir(prepare.map { runtime })
    val manifest = work.resolve("mutation/$target.json")
    val compiler = tools.resolve("compiler.jar")
    compilation.compileTaskProvider.configure { task ->
        task.dependsOn(prepare)
        task.inputs.file(compiler)
        task.outputs.file(manifest)
        task.compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${compiler.absolutePath}", "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${project.projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
    }
    project.tasks.named(mutationTarget.testTask, AbstractTestTask::class.java).configure { task ->
        task.reports.junitXml.required.set(true)
        val files = TestRunFiles(File(project.providers.gradleProperty(TEST_RUN_PROPERTY).get()))
        task.reports.junitXml.outputLocation.set(files.results)
        task.reports.html.outputLocation.set(files.htmlReport)
        task.binaryResultsDirectory.set(files.binaryResults)
        task.ignoreFailures = false
        val failureRecorder = TestRunFailureRecorder(files.failure)
        task.addTestListener(failureRecorder)
        val environment = mapOf(
            ACTIVE_ID_ENV to project.providers.gradleProperty(ACTIVE_ID_PROPERTY).get(),
            HITS_ENV to project.providers.gradleProperty(HITS_PROPERTY).get(),
        )
        task.inputs.properties(environment)
        when (task) {
            is Test -> {
                task.environment(environment)
                // Unlike the environment, these survive a doFirst action that calls setEnvironment
                task.jvmArgumentProviders.add(
                    CommandLineArgumentProvider { environment.map { (key, value) -> "-D$key=$value" } },
                )
            }
            is KotlinNativeTest -> {
                environment.forEach { (key, value) -> task.environment(key, value) }
                task.addRunListener(failureRecorder)
                task.doLast {
                    if (environment.any { (key, value) -> task.environment[key] != value }) {
                        throw GradleException(
                            "The environment of ${task.path} was replaced, so the tests ran without the mutation settings. " +
                                "Add variables with environment(name, value) instead of replacing the whole environment.",
                        )
                    }
                }
            }
            else -> throw GradleException("Unsupported test task: ${task.path}")
        }
    }
    project.gradle.taskGraph.whenReady { graph ->
        val testTask = project.tasks.getByName(mutationTarget.testTask)
        if (!graph.hasTask(testTask)) return@whenReady
        // The preparation build made these outputs, and builds that test other mutants use them at the same time
        (graph.allTasks - testTask).filterNot { it.outputs.files.isEmpty }.forEach { it.enabled = false }
        // Test JVMs wait up to 2 minutes for the lock of Kover's result file, for example if a stopped JVM left it behind
        (testTask as? Test)?.jvmArgumentProviders?.removeIf { it.javaClass.name.startsWith("kotlinx.kover.") }
    }
    project.tasks.register(BUILD_TASK) { task ->
        // Mapping the provider instead would also depend on the test task itself
        task.dependsOn(project.tasks.named(mutationTarget.testTask).get().taskDependencies)
    }
}

private class TestRunFailureRecorder(private val marker: File) : TestListener, KotlinTestRunnerListener {
    override fun beforeSuite(suite: TestDescriptor) {
        // A timed-out run that is still being cancelled can record its failure after the runner has cleared the marker
        if (suite.parent == null) marker.delete()
    }

    override fun beforeTest(testDescriptor: TestDescriptor) = Unit
    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit

    override fun afterSuite(suite: TestDescriptor, result: TestResult) {
        if (suite.parent == null && result.resultType == TestResult.ResultType.FAILURE) record()
    }

    // On Kotlin/Native, the root suite succeeds if the process crashes outside a test, such as in @AfterClass
    override fun runningFailure(failure: Error) = record()

    private fun record() {
        marker.parentFile.mkdirs()
        marker.createNewFile()
    }
}

private fun extract(name: String, destination: File) {
    destination.parentFile.mkdirs()
    val resource = checkNotNull(MutationPlugin::class.java.getResourceAsStream("/com/jsoizo/mutation/$name"))
    resource.use { input -> destination.outputStream().use { input.copyTo(it) } }
}
