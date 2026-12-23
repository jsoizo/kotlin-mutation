package com.jsoizo.mutation

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.io.File

internal fun configureWorker(project: Project) {
    val compilerJar = compilerResource(project.getKotlinPluginVersion())
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val target = mutationTarget.name
    val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
    project.layout.buildDirectory.set(work)
    val tools = work.resolve("tools/$target")
    val runtime = tools.resolve("runtime")
    val prepare = project.tasks.register("prepareMutationTools") { task ->
        task.inputs.property("target", target)
        task.inputs.property("compilerJar", compilerJar)
        task.outputs.dir(tools)
        task.doLast {
            extract(compilerJar, tools.resolve("compiler.jar"))
            extract("common.kt", runtime.resolve("Select.kt"))
            extract(mutationTarget.runtimeSource, runtime.resolve("Env.kt"))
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
        task.outputs.files(manifest, externalSourcesFile(work, target))
        task.compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${compiler.absolutePath}", "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${project.projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
    }
    project.tasks.named(mutationTarget.testTask, AbstractTestTask::class.java).configure { task ->
        task.reports.junitXml.required.set(true)
        task.reports.junitXml.outputLocation.set(work.resolve("test-results/${target}Test"))
        task.ignoreFailures = false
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

private fun extract(name: String, destination: File) {
    destination.parentFile.mkdirs()
    val resource = checkNotNull(MutationPlugin::class.java.getResourceAsStream("/com/jsoizo/mutation/$name"))
    resource.use { input -> destination.outputStream().use { input.copyTo(it) } }
}
