package com.jsoizo.mutation

import org.gradle.testfixtures.ProjectBuilder
import java.io.File
import kotlin.test.Test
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
                "kotlin.incremental" to "true",
                "mutation" to "spaces = kept",
            )
            systemPropertiesArgs = linkedMapOf(
                "mutation.example" to "also kept",
                "kotlin.incremental" to "true",
            )
            isOffline = true
        }

        val invocation = GradleInvocation(gradleHome, rootDir, output, ":shared", start)

        assertEquals(
            listOf(
                gradleHome.resolve("bin/gradle").absolutePath,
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
            ),
            invocation.commandFor("jvm"),
        )
    }

    @Test
    fun selectsEachTargetIndependentlyForAnOnlineRootBuild() {
        val rootDir = File("root")
        val start = ProjectBuilder.builder().build().gradle.startParameter
        val invocation = GradleInvocation(File("gradle"), rootDir, rootDir.resolve("build/mutation"), ":", start)

        val jvm = invocation.commandFor("jvm")
        val macosArm64 = invocation.commandFor("macosArm64")

        assertFalse("--offline" in jvm)
        assertEquals(listOf("-Pmutation.worker=:", "-Pmutation.target=jvm"), jvm.takeLast(2))
        assertEquals(jvm.dropLast(1) + "-Pmutation.target=macosArm64", macosArm64)
    }
}
