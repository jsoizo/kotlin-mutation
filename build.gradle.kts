import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-gradle-plugin`
    `maven-publish`
}

group = "com.jsoizo"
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
            implementationClass = "com.jsoizo.mutation.MutationPlugin"
            displayName = "Kotlin Multiplatform mutation testing"
            description = "Run mutation testing for Kotlin Multiplatform projects on JVM and macOS Arm64."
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

// Published inside the plugin jar, because nothing else uses it
val bundled = configurations.create("bundled") {
    isTransitive = false
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}
configurations.compileOnly { extendsFrom(bundled) }
configurations.testImplementation { extendsFrom(bundled) }

dependencies {
    bundled(project(":contract"))
    compileOnly(libs.kotlin.gradle.plugin)
    implementation(libs.kotlinx.html)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.gradle.plugin)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.jar {
    from("LICENSE") { into("META-INF") }
    from({ bundled.map(::zipTree) }) { exclude("META-INF/**") }
}
java.withSourcesJar()
tasks.named<Jar>("sourcesJar") { from(project(":contract").file("src/main/kotlin")) }
tasks.test { useJUnitPlatform() }

val compilerJars = configurations.create("compilerJars") {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies { add(compilerJars.name, project(":compiler", "compilerPlugins")) }
tasks.processResources { from(compilerJars) { into("com/jsoizo/mutation") } }

tasks.register<Exec>("testMutant") {
    group = "verification"
    description = "Publish the plugin to build/repo and run the KMP sample."
    dependsOn("publishAllPublicationsToSampleRepository")
    commandLine(gradle.gradleHomeDir!!.resolve("bin/gradle"), "-p", "sample", "testMutant")
    if (gradle.startParameter.isOffline) args("--offline")
    listOf("mutation.targets", "mutation.timeoutSeconds", "mutation.failFast", "sample.kotlinVersion").forEach { key ->
        providers.gradleProperty(key).orNull?.let { args("-P$key=$it") }
    }
}

tasks.register("checkSample") {
    group = "verification"
    description = "Run the KMP sample and compare its mutation results with sample/expected-results.txt."
    dependsOn("testMutant")
    val expectedFile = file("sample/expected-results.txt")
    val reportFile = file("sample/build/mutation/report.json")
    val requested = providers.gradleProperty("mutation.targets").orNull?.split(',')?.map(String::trim)
    doLast {
        val results = (JsonSlurper().parse(reportFile) as Map<*, *>)["targets"] as Map<*, *>
        val actual = results.flatMap { (target, result) ->
            ((result as Map<*, *>)["mutants"] as List<*>).map { mutant ->
                val fields = mutant as Map<*, *>
                val change = "${fields["original"]} → ${fields["replacement"]}".replace("\n", "\\n")
                "$target ${fields["file"]}:${fields["line"]}:${fields["column"]} ${fields["status"]} $change"
            }
        }.sorted()
        val targets = requested ?: results.keys
        val expected = expectedFile.readLines().filter { it.substringBefore(' ') in targets }.sorted()
        if (actual.isEmpty() || actual != expected) {
            throw GradleException(
                (listOf("Sample results differ from $expectedFile", "Expected:") + expected + "Actual:" + actual)
                    .joinToString("\n")
            )
        }
    }
}

apply(from = "gradle/check-integration.gradle.kts")
