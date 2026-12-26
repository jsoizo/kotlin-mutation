package com.jsoizo.mutation

import com.jsoizo.mutation.contract.CompilerOption
import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.testing.AbstractTestTask
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.writeText

internal fun configureWorker(project: Project, extension: MutationExtension) {
    val mutationTarget = mutationTargets(project).single { it.name == project.property(TARGET_PROPERTY) }
    val buildRoot = project.layout.buildDirectory.get().asFile
    val work = buildRoot.resolve("mutation/work")
    val files = MutationFiles(work, mutationTarget.name)
    project.layout.buildDirectory.set(work)
    daemonPidFile(Path.of(project.property(HITS_PROPERTY).toString())).writeText(ProcessHandle.current().pid().toString())

    project.configureMutationCompilation(mutationTarget, buildRoot, files, compilerPlugin(project), extension)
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
    buildRoot: File,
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
        val arguments = CompilerOption.MANIFEST.arguments(files.manifest.absolutePath) +
            CompilerOption.SOURCE_ROOT.arguments(projectDir.absolutePath) +
            CompilerOption.BUILD_ROOT.arguments(buildRoot.absolutePath) +
            extension.excludedOperators.get().flatMap { CompilerOption.EXCLUDED_OPERATOR.arguments(it.id) } +
            extension.excludedCalls.get().flatMap(CompilerOption.EXCLUDED_CALL::arguments)
        task.compilerOptions.freeCompilerArgs.addAll(arguments)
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

private fun ZipFile.extractRuntime(name: String, destination: File) {
    val entry = checkNotNull(getEntry("com/jsoizo/mutation/runtime/$name")) {
        "Missing mutation runtime source $name in ${this.name}"
    }
    destination.parentFile.mkdirs()
    getInputStream(entry).use { input -> destination.outputStream().use { input.copyTo(it) } }
}
