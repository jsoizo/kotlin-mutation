import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.mutation) apply false
}

configure(listOf(rootProject, project(":other"))) {
    apply(plugin = "org.jetbrains.kotlin.multiplatform")
    apply(plugin = "com.jsoizo.kotlin-mutation")
    extensions.configure<KotlinMultiplatformExtension> { jvm() }

    val unexpectedTest = tasks.register("unexpectedTest") {
        doLast { error("Mutation testing selected ${project.path} instead of :shared") }
    }
    tasks.named("jvmTest") { dependsOn(unexpectedTest) }
    tasks.matching { it.name == "testMutant" }.configureEach { dependsOn(unexpectedTest) }
    afterEvaluate {
        check(layout.buildDirectory.get().asFile == layout.projectDirectory.dir("build").asFile) {
            "Mutation testing changed the build directory of ${project.path}"
        }
    }
}
