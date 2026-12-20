plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.mutation)
}

repositories { mavenCentral() }

kotlin {
    jvm()
    macosArm64()

    sourceSets {
        commonTest.dependencies { implementation(libs.kotlin.test) }
        jvmTest.dependencies {
            runtimeOnly(libs.junit.engine)
            runtimeOnly(libs.junit.launcher)
        }
    }
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }
