plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-gradle-plugin`
    `maven-publish`
}

group = "io.github.jsoizo"
version = libs.versions.mutation.get()

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

gradlePlugin {
    plugins {
        create("kotlinMutation") {
            id = libs.plugins.mutation.get().pluginId
            implementationClass = "io.github.jsoizo.mutation.MutationPlugin"
            displayName = "Kotlin Multiplatform mutation testing"
            description = "Run boundary mutations against JVM and macOS Arm64 tests."
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            url.set("https://github.com/jsoizo/kotlin-mutation")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                }
            }
        }
    }

    repositories {
        maven {
            name = "sample"
            url = uri(layout.buildDirectory.dir("repo"))
        }
    }
}

dependencies {
    compileOnly(libs.kotlin.gradle.plugin)
    implementation(libs.gson)
    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.jar { from("LICENSE") { into("META-INF") } }
java.withSourcesJar()
tasks.test { useJUnitPlatform() }

val compilerJars = configurations.create("compilerJars") {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies { add(compilerJars.name, project(":compiler", "compilerPlugins")) }
tasks.processResources { from(compilerJars) { into("sculpin") } }

tasks.register<Exec>("testMutant") {
    group = "verification"
    description = "Publish the plugin to build/repo and run the KMP sample."
    dependsOn("publishAllPublicationsToSampleRepository")
    commandLine(gradle.gradleHomeDir!!.resolve("bin/gradle"), "-p", "sample", "testMutant")
    if (gradle.startParameter.isOffline) args("--offline")
    listOf("mutation.targets", "mutation.timeoutSeconds", "sample.kotlinVersion").forEach { key ->
        providers.gradleProperty(key).orNull?.let { args("-P$key=$it") }
    }
}
