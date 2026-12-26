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
import java.util.zip.ZipFile
import kotlin.io.path.writeText

internal fun testRunFailureFile(work: File, target: String) = work.resolve("mutation/$target-test-run-failed")

internal fun configureWorker(project: Project, extension: MutationExtension) {
    val coordinates = compilerCoordinates(project.getKotlinPluginVersion())
    val compilerPlugin = project.configurations.detachedConfiguration(project.dependencies.create(coordinates))
    compilerPlugin.isTransitive = false
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val target = mutationTarget.name
    val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
    project.layout.buildDirectory.set(work)
    daemonPidFile(Path.of(project.property(HITS_PROPERTY).toString())).writeText(ProcessHandle.current().pid().toString())
    val tools = work.resolve("tools/$target")
    val runtime = tools.resolve("runtime")
    val compiler = tools.resolve("compiler.jar")
    val prepare = project.tasks.register("prepareMutationTools") { task ->
        task.inputs.property("target", target)
        task.inputs.files(compilerPlugin).withPropertyName("compilerPlugin")
        task.outputs.dir(tools)
        task.doLast {
            val jar = compilerPlugin.singleFile
            jar.copyTo(compiler, overwrite = true)
            ZipFile(jar).use { archive ->
                archive.extractRuntime("common.kt", runtime.resolve("Select.kt"))
                archive.extractRuntime(mutationTarget.runtime.source, runtime.resolve("Env.kt"))
            }
        }
    }
    val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
    val compilation = kotlin.targets.getByName(target).compilations.getByName("main")
    // commonMain would also expose the runtime to compilations of other targets
    compilation.defaultSourceSet.kotlin.srcDir(prepare.map { runtime })
    val manifest = work.resolve("mutation/$target.json")
    compilation.compileTaskProvider.configure { task ->
        task.dependsOn(prepare)
        task.inputs.file(compiler)
        task.outputs.file(manifest)
        task.compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${compiler.absolutePath}", "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${project.projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
        val exclusions = extension.excludedOperators.get().map { "excludedOperator=${it.id}" } +
            extension.excludedCalls.get().map { "excludedCall=$it" }
        task.compilerOptions.freeCompilerArgs.addAll(
            exclusions.flatMap { listOf("-P", "plugin:com.jsoizo.kotlin-mutation:$it") },
        )
    }
    project.tasks.named(mutationTarget.testTask, AbstractTestTask::class.java).configure { task ->
        task.reports.junitXml.required.set(true)
        task.reports.junitXml.outputLocation.set(work.resolve("test-results/${target}Test"))
        task.ignoreFailures = false
        extension.excludedTests.get().forEach { task.filter.excludeTestsMatching(it) }
        val failureRecorder = TestRunFailureRecorder(testRunFailureFile(work, target))
        task.addTestListener(failureRecorder)
        val environment = mapOf(
            ACTIVE_ID_ENV to project.providers.gradleProperty(ACTIVE_ID_PROPERTY).get(),
            HITS_ENV to project.providers.gradleProperty(HITS_PROPERTY).get(),
        )
        task.inputs.properties(environment)
        val failFast = project.providers.gradleProperty(FAIL_FAST_PROPERTY).orNull.toBoolean()
        when (task) {
            is Test -> {
                if (failFast) task.failFast = true
                task.environment(environment)
                // Unlike the environment, these survive a doFirst action that calls setEnvironment
                task.jvmArgumentProviders.add(
                    CommandLineArgumentProvider { environment.map { (key, value) -> "-D$key=$value" } },
                )
                // Test JVMs wait up to 2 minutes for the lock of Kover's result file, for example if a stopped JVM left it behind
                project.gradle.taskGraph.whenReady {
                    task.jvmArgumentProviders.removeIf { it.javaClass.name.startsWith("kotlinx.kover.") }
                }
            }
            is KotlinNativeTest -> {
                environment.forEach { (key, value) -> task.environment(key, value) }
                task.addRunListener(failureRecorder)
                if (failFast) task.addTestListener(NativeFailFast(Path.of(environment.getValue(HITS_ENV))))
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

/** Kotlin/Native test tasks do not support Gradle's `failFast` ([KT-32108](https://youtrack.jetbrains.com/issue/KT-32108)). */
private class NativeFailFast(private val hits: Path) : TestListener {
    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun afterSuite(suite: TestDescriptor, result: TestResult) = Unit
    override fun beforeTest(testDescriptor: TestDescriptor) = Unit

    override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {
        if (result.resultType == TestResult.ResultType.FAILURE) stopTestProcesses(hits)
    }
}

private fun ZipFile.extractRuntime(name: String, destination: File) {
    val entry = checkNotNull(getEntry("com/jsoizo/mutation/runtime/$name")) {
        "Missing mutation runtime source $name in ${this.name}"
    }
    destination.parentFile.mkdirs()
    getInputStream(entry).use { input -> destination.outputStream().use { input.copyTo(it) } }
}
