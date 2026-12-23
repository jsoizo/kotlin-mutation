package com.jsoizo.mutation

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

internal data class MutationTarget(val name: String, val runtimeSource: String) {
    val testTask: String get() = "${name}Test"
}

internal fun mutationTargets(project: Project): List<MutationTarget> {
    val macArm = System.getProperty("os.name") == "Mac OS X" && System.getProperty("os.arch") == "aarch64"
    return project.extensions.getByType(KotlinMultiplatformExtension::class.java).targets
        .mapNotNull { target -> runtimeSource(target, macArm)?.let { MutationTarget(target.name, it) } }
        .sortedWith(compareBy({ it.runtimeSource }, { it.name }))
}

private fun runtimeSource(target: KotlinTarget, macArm: Boolean): String? = when {
    target.platformType == KotlinPlatformType.jvm -> "jvm.kt"
    macArm && target is KotlinNativeTarget && target.konanTarget.name == "macos_arm64" -> "macosArm64.kt"
    else -> null
}
