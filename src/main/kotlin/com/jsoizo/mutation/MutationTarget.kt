package com.jsoizo.mutation

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

internal enum class MutationRuntime(val source: String) {
    JVM("jvm.kt"),
    MACOS_ARM64("macosArm64.kt"),
}

internal data class MutationTarget(val name: String, val runtime: MutationRuntime) {
    val testTask: String get() = "${name}Test"
}

internal fun mutationTargets(project: Project): List<MutationTarget> {
    val macArm = System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64"
    return project.extensions.getByType(KotlinMultiplatformExtension::class.java).targets
        .mapNotNull { target -> runtime(target, macArm)?.let { MutationTarget(target.name, it) } }
        .sortedWith(compareBy({ it.runtime }, { it.name }))
}

private fun runtime(target: KotlinTarget, macArm: Boolean): MutationRuntime? = when {
    target.platformType == KotlinPlatformType.jvm -> MutationRuntime.JVM
    macArm && target is KotlinNativeTarget && target.konanTarget.name == "macos_arm64" -> MutationRuntime.MACOS_ARM64
    else -> null
}
