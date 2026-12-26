package com.jsoizo.mutation

import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.testing.AbstractTestTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.writeText

internal fun configureWorker(project: Project, extension: MutationExtension) {
    val coordinates = compilerCoordinates(project.getKotlinPluginVersion())
    val compilerPlugin = project.configurations.detachedConfiguration(project.dependencies.create(coordinates))
    compilerPlugin.isTransitive = false
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
    val files = MutationFiles(work, mutationTarget.name)
    project.layout.buildDirectory.set(work)
    daemonPidFile(Path.of(project.property(HITS_PROPERTY).toString())).writeText(ProcessHandle.current().pid().toString())

    project.configureMutationCompilation(mutationTarget, files, compilerPlugin, extension)
    val testTask = project.tasks.named(mutationTarget.testTask, AbstractTestTask::class.java)
    testTask.configure { task ->
        task.configureMutationTest(files, extension.excludedTests.get())
    }
    project.tasks.register(BUILD_TASK) { task ->
        // Mapping the provider instead would also depend on the test task itself
        task.dependsOn(testTask.get().taskDependencies)
    }
}

private fun Project.configureMutationCompilation(
    mutationTarget: MutationTarget,
    files: MutationFiles,
    compilerPlugin: FileCollection,
    extension: MutationExtension,
) {
    val target = mutationTarget.name
    val tools = files.tools
    val compiler = tools.resolve("compiler.jar")
    val runtime = tools.resolve("runtime")
    val prepare = tasks.register("prepareMutationTools") { task ->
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
    val kotlin = extensions.getByType(KotlinMultiplatformExtension::class.java)
    val compilation = kotlin.targets.getByName(target).compilations.getByName("main")
    // commonMain would also expose the runtime to compilations of other targets
    compilation.defaultSourceSet.kotlin.srcDir(prepare.map { runtime })
    compilation.compileTaskProvider.configure { task ->
        task.dependsOn(prepare)
        task.inputs.file(compiler)
        task.outputs.file(files.manifest)
        task.compilerOptions.freeCompilerArgs.addAll(
            "-Xplugin=${compiler.absolutePath}", "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${files.manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
        val exclusions = extension.excludedOperators.get().map { "excludedOperator=${it.id}" } +
            extension.excludedCalls.get().map { "excludedCall=$it" }
        task.compilerOptions.freeCompilerArgs.addAll(
            exclusions.flatMap { listOf("-P", "plugin:com.jsoizo.kotlin-mutation:$it") },
        )
    }
}

private fun ZipFile.extractRuntime(name: String, destination: File) {
    val entry = checkNotNull(getEntry("com/jsoizo/mutation/runtime/$name")) {
        "Missing mutation runtime source $name in ${this.name}"
    }
    destination.parentFile.mkdirs()
    getInputStream(entry).use { input -> destination.outputStream().use { input.copyTo(it) } }
}
