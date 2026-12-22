package com.jsoizo.mutation

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.AbstractTestTask
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest
import java.io.File
import java.io.IOException
import java.nio.file.Files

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

private const val BUILD_TASK = "buildMutationTests"

private fun externalSourcesFile(work: File, target: String) = work.resolve("mutation/$target-external-sources.json")

class MutationPlugin : Plugin<Project> {
    private val supported = listOf("jvm", "macosArm64")

    override fun apply(project: Project) {
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            when (project.findProperty("mutation.worker")) {
                project.path -> project.afterEvaluate { configureWorker(project) }
                null -> project.tasks.register("testMutant") { task ->
                    task.group = "verification"
                    task.description = "Run boundary mutation tests on supported KMP targets."
                    task.notCompatibleWithConfigurationCache("Starts separate Gradle test builds")
                    task.doLast { runMutations(project) }
                }
            }
        }
    }

    private fun configureWorker(project: Project) {
        val compilerJar = compilerResource(project.getKotlinPluginVersion())
        val target = project.property("mutation.target") as String
        require(target in supported) { "Unsupported target: $target" }
        val work = project.layout.buildDirectory.dir("mutation/work").get().asFile
        project.layout.buildDirectory.set(work)
        val tools = work.resolve("tools/$target")
        val prepare = project.tasks.register("prepareMutationTools") { task ->
            task.inputs.property("target", target)
            task.inputs.property("compilerJar", compilerJar)
            task.outputs.dir(tools)
            task.doLast {
                extract(compilerJar, tools.resolve("compiler.jar"))
                extract("common.kt", tools.resolve("shared/Select.kt"))
                extract("$target.kt", tools.resolve("platform/Env.kt"))
            }
        }
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val compilation = kotlin.targets.getByName(target).compilations.getByName("main")
        kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(tools.resolve("shared"))
        compilation.defaultSourceSet.kotlin.srcDir(tools.resolve("platform"))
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
        project.tasks.named("${target}Test", AbstractTestTask::class.java).configure { task ->
            task.reports.junitXml.required.set(true)
            task.reports.junitXml.outputLocation.set(work.resolve("test-results/${target}Test"))
            task.ignoreFailures = false
            val environment = mapOf(
                ACTIVE_ID_ENV to project.providers.gradleProperty(ACTIVE_ID_PROPERTY).get(),
                HITS_ENV to project.providers.gradleProperty(HITS_PROPERTY).get(),
            )
            task.inputs.properties(environment)
            when (task) {
                is Test -> task.environment(environment)
                is KotlinNativeTest -> environment.forEach { (key, value) -> task.environment(key, value) }
                else -> throw GradleException("Unsupported test task: ${task.path}")
            }
        }
        project.tasks.register(BUILD_TASK) { task ->
            // Mapping the provider instead would also depend on the test task itself
            task.dependsOn(project.tasks.named("${target}Test").get().taskDependencies)
        }
    }

    private fun extract(name: String, destination: File) {
        destination.parentFile.mkdirs()
        val resource = checkNotNull(javaClass.getResourceAsStream("/com/jsoizo/mutation/$name"))
        resource.use { input -> destination.outputStream().use { input.copyTo(it) } }
    }

    private fun runMutations(project: Project) {
        val version = project.getKotlinPluginVersion()
        project.logger.lifecycle("Kotlin $version: using ${compilerResource(version)}")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val macArm = System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64"
        val available = supported.filter { it in kotlin.targets.names && (it == "jvm" || macArm) }
        val selection = project.providers.gradleProperty("mutation.targets").orNull
        val targets = selection?.split(',')?.map(String::trim)?.distinct() ?: available
        require(targets.isNotEmpty() && available.containsAll(targets)) {
            "Invalid -Pmutation.targets value. Available targets: $available"
        }
        val timeout = project.providers.gradleProperty("mutation.timeoutSeconds").orNull?.toInt()
        require(timeout == null || timeout > 0) { "mutation.timeoutSeconds must be positive" }
        val output = project.layout.buildDirectory.dir("mutation").get().asFile
        val gradle = checkNotNull(project.gradle.gradleHomeDir).resolve("bin/gradle")
        val command = buildList {
            addAll(listOf(gradle.absolutePath, "-p", project.rootDir.absolutePath))
            addAll(listOf("--project-cache-dir", output.resolve("cache").absolutePath))
            addAll(listOf("--no-build-cache", "--no-configuration-cache", "-Pkotlin.incremental=false"))
            val start = project.gradle.startParameter
            start.projectProperties.filterKeys { !it.startsWith("mutation.") && it != "kotlin.incremental" }
                .forEach { (key, value) -> add("-P$key=$value") }
            start.systemPropertiesArgs.forEach { (key, value) -> add("-D$key=$value") }
            add("-Pmutation.worker=${project.path}")
            if (project.gradle.startParameter.isOffline) add("--offline")
        }
        val runner = MutationRunner()
        val work = output.resolve("work")
        val results = targets.associateWith { target ->
            val externalSources = externalSourcesFile(work, target)
            Files.deleteIfExists(externalSources.toPath())
            val result = runner.runTarget(
                target, work, output, command + "-Pmutation.target=$target",
                project.absoluteProjectPath(BUILD_TASK), project.absoluteProjectPath("${target}Test"), timeout,
            )
            if (externalSources.isFile) {
                val paths = try {
                    Json.decodeFromString<List<String>>(externalSources.readText())
                } catch (error: Exception) {
                    if (error !is IOException && error !is SerializationException) throw error
                    project.logger.warn("Could not read skipped $target sources from $externalSources. ${error.message}")
                    emptyList()
                }
                paths.forEach { path ->
                    project.logger.warn(
                        "Mutation testing skipped $target source $path because it resolves outside the module directory.",
                    )
                }
            }
            project.logger.lifecycle("$target baseline: ${result.baseline.status}")
            result.mutants.forEach {
                project.logger.lifecycle("$target ${it.file}:${it.line}:${it.column} ${it.status}")
            }
            result
        }
        MutationReport.write(output, project.projectDir, results)
        project.logger.lifecycle("Mutation report: ${output.resolve("report.html").toURI()}")
        if (results.values.any { it.failed }) {
            throw GradleException("Mutation testing failed. See $output/report.json")
        }
    }
}
