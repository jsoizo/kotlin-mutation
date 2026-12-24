package com.jsoizo.mutation

import org.gradle.testfixtures.ProjectBuilder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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
        }

        val invocation = GradleInvocation(gradleHome, rootDir, ":shared", start)

        val command = invocation.commandFor("jvm", output.resolve("cache"))

        assertEquals(gradleHome.resolve("bin/gradle").absolutePath, command.first())
        val consecutiveArguments = command.zipWithNext()
        assertContains(consecutiveArguments, "-p" to rootDir.absolutePath)
        assertContains(consecutiveArguments, "--project-cache-dir" to output.resolve("cache").absolutePath)
        assertEquals(
            listOf(
                "-p", rootDir.absolutePath,
                "--project-cache-dir", output.resolve("cache").absolutePath,
                "--no-build-cache",
                "--no-configuration-cache",
                "-Pkotlin.incremental=false",
                "-Psample.kotlinVersion=2.3.21",
                "-Pmutation=spaces = kept",
                "-Dmutation.example=also kept",
                "-Dkotlin.incremental=true",
                "-Pmutation.worker=:shared",
                "--offline",
                "-Pmutation.target=jvm",
            ).sorted(),
            command.drop(1).sorted(),
        )
    }

    @Test
    fun selectsEachTargetIndependentlyForAnOnlineRootBuild() {
        val rootDir = File("root")
        val start = ProjectBuilder.builder().build().gradle.startParameter
        val invocation = GradleInvocation(File("gradle"), rootDir, ":", start)

        val commands = listOf("jvm", "macosArm64").associateWith { invocation.commandFor(it, File("cache")) }

        for ((target, command) in commands) {
            assertFalse("--offline" in command)
            assertEquals(
                listOf("-Pmutation.worker=:", "-Pmutation.target=$target").sorted(),
                command.filter { it.startsWith("-Pmutation.") }.sorted(),
            )
        }
    }
}
