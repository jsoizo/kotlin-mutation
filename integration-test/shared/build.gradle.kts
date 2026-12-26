import com.jsoizo.mutation.MutationOperator

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.mutation)
    alias(libs.plugins.kover) apply false
}

repositories {
    exclusiveContent {
        forRepository { maven { url = uri(rootDir.resolve("../build/compiler-repo")) } }
        filter { includeModuleByRegex("""com\.jsoizo""", "kotlin-mutation-compiler-.*") }
    }
    mavenCentral()
}

val scenario = providers.gradleProperty("integration.scenario").get()
if (scenario == "kover") apply(plugin = "org.jetbrains.kotlinx.kover")
if (scenario == "serialization") apply(plugin = "org.jetbrains.kotlin.plugin.serialization")

if (scenario == "excluded-tests") mutation { excludedTests.add("integration.LimitsTest.checksBoundary") }
if (scenario == "excluded-operators") mutation { excludedOperators.set(MutationOperator.entries) }
if (scenario.startsWith("fail-fast")) mutation { failFast = true }

val generateSource = tasks.register("generateSource") {
    val directory = layout.buildDirectory.dir("generated/fixture")
    outputs.dir(directory)
    doLast { directory.get().file("Generated.kt").asFile.writeText("fun isGenerated(value: Int): Boolean = value < 20\n") }
}

kotlin {
    jvm()
    if (scenario == "cross-target") macosArm64()

    sourceSets {
        commonMain { kotlin.srcDir(generateSource) }
        if (scenario == "serialization") {
            jvmMain {
                kotlin.srcDir("src/serialization/kotlin")
                dependencies { implementation(libs.kotlinx.serialization.json) }
            }
            jvmTest { kotlin.srcDir("src/serializationTest/kotlin") }
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            if (scenario != "junit4") {
                runtimeOnly(libs.junit.engine)
                runtimeOnly(libs.junit.launcher)
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    if (scenario == "junit4") useJUnit() else useJUnitPlatform()
    systemProperty("integration.scenario", scenario)
    systemProperty("integration.projectValue", providers.gradleProperty("integration.projectValue").get())
    systemProperty("integration.systemValue", providers.systemProperty("integration.systemValue").get())
    when (scenario) {
        "junit4" -> doFirst {
            check(systemProperties.put("fixture.started", "true") == null) { "Reused test task" }
        }
        "failing-finalizer" -> finalizedBy("cleanupFixture")
        "reset-environment" -> doFirst { setEnvironment(System.getenv()) }
        "kover" -> doFirst {
            check(allJvmArgs.none { it.startsWith("-javaagent:") && "kover" in it }) { "Kover would lock its result file" }
        }
        "post-test-failure" -> {
            val baselineCompleted = layout.projectDirectory.file("build/mutation/post-test-baseline").asFile
            val postTestRun = providers.gradleProperty("integration.postTestRun").get()
            doLast {
                check(baselineCompleted.createNewFile()) { "Fixture post-test action failed ($postTestRun)" }
            }
        }
        "endless-output" -> testLogging.showStandardStreams = true
        "daemon-crash" -> {
            val activeId = providers.gradleProperty("mutation.activeId")
            doFirst { if (activeId.get() == "1") Runtime.getRuntime().halt(1) }
        }
        "cross-target" -> dependsOn("compileKotlinMacosArm64")
    }
}

tasks.register("cleanupFixture") {
    doLast { error("Fixture cleanup failed") }
}
