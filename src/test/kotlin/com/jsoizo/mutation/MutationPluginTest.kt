package com.jsoizo.mutation

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MutationPluginTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun findsJvmTargetsByPlatformInsteadOfName() {
        val project = multiplatformProject()
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("desktop")
            linuxX64("jvm")
        }

        assertEquals(listOf(MutationTarget("desktop", MutationRuntime.JVM)), mutationTargets(project))
    }

    @Test
    fun registersTheTaskInWorkerBuildsWithoutRunningIt() {
        assertTrue(multiplatformProject().tasks.getByName("testMutant").enabled)
        for (worker in listOf(":", ":other")) {
            assertFalse(multiplatformProject(worker).tasks.getByName("testMutant").enabled, worker)
        }
    }

    private fun multiplatformProject(worker: String? = null): Project =
        ProjectBuilder.builder().withProjectDir(directory).build().also { project ->
            worker?.let { project.extensions.extraProperties.set(WORKER_PROPERTY, it) }
            project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
            project.pluginManager.apply(MutationPlugin::class.java)
        }
}
