import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
    // The oldest supported compiler reads these classes when it builds its compiler plugin
    languageVersion.set(KotlinVersion.KOTLIN_2_3)
    apiVersion.set(KotlinVersion.KOTLIN_2_3)
}

dependencies { implementation(libs.kotlinx.serialization.core) }
