import com.jsoizo.komutant.checks.readReport
import com.vanniktech.maven.publish.DeploymentValidation
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.plugin.compatibility.compatibility
import org.gradle.plugins.signing.SigningExtension

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("com.jsoizo.build:build-logic") }
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.maven.publish.base)
    alias(libs.plugins.spotless)
    id("com.gradle.plugin-publish") version "2.2.1"
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.jsoizo"

version = libs.versions.mutation.get()

val isSnapshot = version.toString().endsWith("-SNAPSHOT")

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        extraWarnings.set(true)
        freeCompilerArgs.add("-Xreturn-value-checker=check")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

spotless {
    kotlin {
        target("**/*.kt", "**/*.kts")
        targetExclude(
            "**/build/**",
            // Coding agents keep worktrees of other branches here
            ".claude/**",
            // The lists of mutants next to these files name lines and columns
            "compiler/src/test/examples/**",
        )
        ktfmt(libs.versions.ktfmt.get()).kotlinlangStyle().configure { it.setMaxWidth(120) }
    }
}

gradlePlugin {
    website = "https://github.com/jsoizo/komutant"
    vcsUrl = "https://github.com/jsoizo/komutant"
    plugins {
        create("kotlinMutation") {
            id = libs.plugins.mutation.get().pluginId
            implementationClass = "com.jsoizo.komutant.MutationPlugin"
            tags.set(listOf("kotlin", "multiplatform", "mutation-testing"))
            displayName = "Komutant"
            description = "Run mutation testing for Kotlin Multiplatform and Kotlin/JVM projects."
            compatibility {
                features {
                    configurationCache = false
                    isolatedProjects = false
                }
            }
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("Komutant")
            description.set("Gradle plugin for mutation testing Kotlin Multiplatform and Kotlin/JVM projects.")
            inceptionYear.set("2026")
            url.set("https://github.com/jsoizo/komutant")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                }
            }
            developers {
                developer {
                    id.set("jsoizo")
                    name.set("Jun Sekine")
                    url.set("https://github.com/jsoizo")
                }
            }
            scm {
                url.set("https://github.com/jsoizo/komutant")
                connection.set("scm:git:https://github.com/jsoizo/komutant.git")
                developerConnection.set("scm:git:ssh://git@github.com/jsoizo/komutant.git")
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

val hasSigningKey =
    providers.gradleProperty("signingInMemoryKey").isPresent ||
        providers.gradleProperty("signing.keyId").isPresent ||
        providers.gradleProperty("signing.secretKeyRingFile").isPresent

mavenPublishing {
    // The release workflow waits for Maven Central in a job that can be rerun. Uploading the same version again fails.
    publishToMavenCentral(automaticRelease = true, validateDeployment = DeploymentValidation.VALIDATED)
    signAllPublications()
}

// Local publication and the Gradle Plugin Portal job run without the Maven Central signing key.
// Signing tasks skip there, while Maven Central publication requires the key for releases below.
extensions.configure<SigningExtension>("signing") {
    isRequired = false
}

if (isSnapshot) {
    val publishPlugin = "publishPluginMavenPublicationToMavenCentralRepository"
    val publishMarker = "publishKotlinMutationPluginMarkerMavenPublicationToMavenCentralRepository"
    tasks
        .matching { it.name == publishPlugin }
        .configureEach {
            mustRunAfter(":compiler:publishToMavenCentral")
        }
    tasks
        .matching { it.name == publishMarker }
        .configureEach {
            mustRunAfter(publishPlugin)
        }
}

if (!isSnapshot) {
    tasks.withType<PublishToMavenRepository>().configureEach {
        if (name.endsWith("ToMavenCentralRepository")) {
            doFirst {
                check(hasSigningKey) {
                    "Set signingInMemoryKey or signing.keyId to sign the Maven Central publication."
                }
            }
        }
    }
}

val bundled =
    configurations.create("bundled") {
        isTransitive = false
        isCanBeConsumed = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    }

configurations.compileOnly { extendsFrom(bundled) }

configurations.testImplementation { extendsFrom(bundled) }

// Shadow publishes only the dependencies of its own configuration by default
configurations.shadowRuntimeElements { extendsFrom(configurations.implementation.get()) }

dependencies {
    bundled(project(":contract"))
    bundled(libs.kotlinx.html)
    compileOnly(gradleKotlinDsl())
    compileOnly(libs.kotlin.gradle.plugin)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jna.platform)
    testImplementation(libs.kotlin.gradle.plugin)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.api)
    testImplementation(libs.json.schema.validator)
    testRuntimeOnly(libs.junit.engine)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.shadowJar {
    archiveClassifier.set("")
    configurations.set(listOf(bundled))
    from("LICENSE") { into("META-INF") }
    // Gradle would mix the classes with those of another version that a plugin of the user's build brings
    relocate("kotlinx.html", "com.jsoizo.komutant.shaded.html")
    minimize()
}

java.withSourcesJar()

tasks.named<Jar>("sourcesJar") { from(project(":contract").file("src/main/kotlin")) }

tasks.test {
    useJUnitPlatform()
    inputs.dir("schemas").withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.processResources {
    val metadata =
        mapOf(
            "group" to project.group.toString(),
            "version" to project.version.toString(),
            "kotlinLines" to
                listOf(libs.versions.kotlin23, libs.versions.kotlin24, libs.versions.kotlin).joinToString(",") {
                    it.get().substringBeforeLast('.')
                },
        )
    inputs.properties(metadata)
    filesMatching("com/jsoizo/komutant/configuration/compiler.properties") { expand(metadata) }
}

tasks.register("publishLocalPlugins") {
    group = "publishing"
    description = "Publish the Gradle and compiler plugins to separate local Maven repositories."
    dependsOn("publishAllPublicationsToSampleRepository", ":compiler:publishAllPublicationsToCompilerRepository")
}

fun registerSample(directory: String, name: String, runTask: String, checkTask: String) {
    tasks.register<Exec>(runTask) {
        group = "verification"
        description = "Publish both plugins locally and run the $name sample."
        dependsOn("publishLocalPlugins")
        val launcher = if (System.getProperty("os.name").startsWith("Windows")) "gradle.bat" else "gradle"
        commandLine(gradle.gradleHomeDir!!.resolve("bin/$launcher"), "-p", directory, "testMutant")
        if (gradle.startParameter.isOffline) args("--offline")
        listOf(
                "komutant.targets",
                "komutant.baselineTimeoutSeconds",
                "komutant.timeoutSeconds",
                "komutant.failFast",
                "komutant.diffBase",
                "komutant.diffScope",
                "komutant.failOnSurvivors",
                "komutant.selectRelevantTests",
                "sample.kotlinVersion",
                "sample.agpVersion",
                "sample.androidFirst",
                "sample.existingHostTests",
            )
            .forEach { key ->
                providers.gradleProperty(key).orNull?.let { args("-P$key=$it") }
            }
    }

    tasks.register(checkTask) {
        group = "verification"
        description = "Run the $name sample and compare its mutation results with $directory/expected-results.txt."
        dependsOn(runTask)
        val expectedFile = file("$directory/expected-results.txt")
        val reportFile = file("$directory/build/komutant/report.json")
        val requested = providers.gradleProperty("komutant.targets").orNull?.split(',')?.map(String::trim)
        doLast {
            val results = readReport(reportFile).targets
            val actual =
                results
                    .flatMap { (target, result) ->
                        result.mutants.map { mutant ->
                            val change = "${mutant.original} → ${mutant.replacement}".replace("\n", "\\n")
                            "$target ${mutant.file}:${mutant.line}:${mutant.column} ${mutant.status} $change"
                        }
                    }
                    .sorted()
            val targets = requested ?: results.keys
            val expected = expectedFile.readLines().filter { it.substringBefore(' ') in targets }.sorted()
            if (actual.isEmpty() || actual != expected) {
                throw GradleException(
                    (listOf("Sample results differ from $expectedFile", "Expected:") + expected + "Actual:" + actual)
                        .joinToString("\n"),
                )
            }
        }
    }
}

registerSample("samples/kmp", "KMP", runTask = "testMutant", checkTask = "checkSample")

registerSample("samples/android", "Android", runTask = "testMutantAndroid", checkTask = "checkAndroidSample")

registerSample("samples/ios", "Apple simulator", runTask = "testMutantIos", checkTask = "checkIosSample")

apply(from = "gradle/check-integration.gradle.kts")
