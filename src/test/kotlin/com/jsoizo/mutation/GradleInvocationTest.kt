package com.jsoizo.mutation

import org.gradle.api.logging.LogLevel
import org.gradle.testfixtures.ProjectBuilder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class GradleInvocationTest {
    @Test
    fun forwardsChildBuildOptionsAndKeepsMutationPropertiesUnderPluginControl() {
        val gradleHome = File("Gradle home")
        val rootDir = File("root project")
        val output = rootDir.resolve("shared/build/mutation")
        val start = ProjectBuilder.builder().build().gradle.startParameter.apply {
            projectProperties = linkedMapOf(
                "sample.kotlinVersion" to "2.3.21",
                "mutation.worker" to ":other",
                "mutation.target" to "macosArm64",
                "mutation.activeId" to "999",
                "mutation.hits" to "stale",
                "mutation.timeoutSeconds" to "60",
                "mutation.unknownOption" to "keep out of the child build",
                "kotlin.incremental" to "true",
                "mutation" to "spaces = kept",
            )
            systemPropertiesArgs = linkedMapOf(
                "mutation.example" to "also kept",
                "kotlin.incremental" to "true",
            )
            isOffline = true
            logLevel = LogLevel.INFO
        }

        val invocation = GradleInvocation(gradleHome, rootDir, ":shared", start, daemonEnabled = true)

        val command = assertIs<GradleCommand.Tooling>(
            invocation.commandFor(MutationTarget("desktop", MutationRuntime.JVM), output.resolve("cache"), output.resolve("run")),
        )

        assertEquals(gradleHome, command.gradleHome)
        assertEquals(rootDir, command.rootDir)
        assertEquals(
            listOf(
                "--no-build-cache",
                "--no-configuration-cache",
                "-Pkotlin.incremental=false",
                "-Psample.kotlinVersion=2.3.21",
                "-Pmutation=spaces = kept",
                "-Dmutation.example=also kept",
                "-Dkotlin.incremental=true",
                "-Dorg.gradle.logging.level=info",
                "-Pmutation.worker=:shared",
                "--offline",
                "--project-cache-dir", output.resolve("cache").absolutePath,
                "-Pmutation.target=desktop",
                "-Pmutation.testRun=${output.resolve("run").absolutePath}",
            ),
            command.arguments,
        )
    }

    @Test
    fun selectsEachTargetIndependentlyForAnOnlineRootBuild() {
        val gradleHome = File("Gradle home")
        val rootDir = File("root project")
        val start = ProjectBuilder.builder().build().gradle.startParameter
        val invocation = GradleInvocation(gradleHome, rootDir, ":", start, daemonEnabled = true)

        val native = assertIs<GradleCommand.Cli>(
            invocation.commandFor(MutationTarget("host", MutationRuntime.MACOS_ARM64), File("cache"), File("run")),
        ).command
        val jvm = assertIs<GradleCommand.Tooling>(
            invocation.commandFor(MutationTarget("desktop", MutationRuntime.JVM), File("cache"), File("run")),
        ).arguments

        assertEquals(gradleHome.resolve("bin/gradle").absolutePath, native.first())
        assertContains(native.zipWithNext(), "-p" to rootDir.absolutePath)
        for ((target, arguments) in mapOf("desktop" to jvm, "host" to native)) {
            assertFalse("--offline" in arguments)
            assertEquals(
                listOf("-Pmutation.worker=:", "-Pmutation.target=$target", "-Pmutation.testRun=${File("run").absolutePath}"),
                arguments.filter { it.startsWith("-Pmutation.") },
            )
        }
    }

    @Test
    fun usesTheCommandLineForJvmTargetsWhenTheDaemonIsDisabled() {
        val rootDir = File("root project")
        val start = ProjectBuilder.builder().build().gradle.startParameter
        val invocation = GradleInvocation(File("Gradle home"), rootDir, ":", start, daemonEnabled = false)

        assertIs<GradleCommand.Cli>(invocation.commandFor(MutationTarget("desktop", MutationRuntime.JVM), File("cache"), File("run")))
    }
}
