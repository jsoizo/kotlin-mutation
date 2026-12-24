package com.jsoizo.mutation

import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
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
        task.outputs.file(manifest)
        task.compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${compiler.absolutePath}", "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${project.projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
    }
    project.providers.gradleProperty(IDS_PROPERTY).orNull?.let { ids ->
        val request = TestRequest(
            ids = ids.split(',').map(String::toInt),
            limitSeconds = project.providers.gradleProperty(LIMIT_PROPERTY).get().toLong(),
            runs = File(project.providers.gradleProperty(RUNS_PROPERTY).get()),
            logs = File(project.providers.gradleProperty(LOGS_PROPERTY).get()),
        )
        val task = project.tasks.named(mutationTarget.testTask, AbstractTestTask::class.java)
        // Build scripts can add actions to the task until the task graph is ready
        project.gradle.taskGraph.whenReady { RepeatedTestTask(task.get(), request).install() }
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
