package com.jsoizo.mutation

import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import java.nio.file.Path
import kotlin.io.path.writeText

internal fun configureWorker(project: Project, extension: MutationExtension) {
    val compilerJar = compilerResource(project.getKotlinPluginVersion())
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
    val files = MutationFiles(work, mutationTarget.name)
    project.layout.buildDirectory.set(work)
    daemonPidFile(Path.of(project.property(HITS_PROPERTY).toString())).writeText(ProcessHandle.current().pid().toString())

    project.configureMutationCompilation(mutationTarget, files, compilerJar, extension)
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
    compilerJar: String,
    extension: MutationExtension,
) {
    val target = mutationTarget.name
    val tools = files.tools
    val compiler = tools.resolve("compiler.jar")
    val runtime = tools.resolve("runtime")
    val prepare = tasks.register("prepareMutationTools") { task ->
        task.inputs.property("target", target)
        task.inputs.property("compilerJar", compilerJar)
        task.outputs.dir(tools)
        task.doLast {
            extract(compilerJar, compiler)
            extract("common.kt", runtime.resolve("Select.kt"))
            extract(mutationTarget.runtime.source, runtime.resolve("Env.kt"))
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
            "-P", "plugin:com.jsoizo.kotlin-mutation:manifest=${files.manifest.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:sourceRoot=${projectDir.absolutePath}",
            "-P", "plugin:com.jsoizo.kotlin-mutation:toolsRoot=${tools.absolutePath}",
        )
        val exclusions = extension.excludedOperators.get().map { "excludedOperator=${it.id}" } +
            extension.excludedCalls.get().map { "excludedCall=$it" }
        task.compilerOptions.freeCompilerArgs.addAll(
            exclusions.flatMap { listOf("-P", "plugin:com.jsoizo.kotlin-mutation:$it") },
        )
    }
    // Compiler plugins run in the order of their classpath. Compose removes the positions of the code that it changes, and
    // serialization copies code into generated functions, so both must run after the mutants are embedded.
    when (mutationTarget.runtime) {
        MutationRuntime.JVM -> tasks.named(compilation.compileKotlinTaskName, KotlinJvmCompile::class.java).configure { task ->
            task.pluginClasspath.setFrom(compiler, task.pluginClasspath.from.toList())
        }
        MutationRuntime.MACOS_ARM64 -> tasks.named(compilation.compileKotlinTaskName, KotlinNativeCompile::class.java).configure { task ->
            task.compilerPluginClasspath = project.files(compiler, task.compilerPluginClasspath)
        }
    }
}

private fun extract(name: String, destination: File) {
    destination.parentFile.mkdirs()
    val resource = checkNotNull(MutationPlugin::class.java.getResourceAsStream("/com/jsoizo/mutation/$name"))
    resource.use { input -> destination.outputStream().use { input.copyTo(it) } }
}
