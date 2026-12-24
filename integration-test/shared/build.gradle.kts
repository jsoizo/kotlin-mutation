plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.mutation)
    alias(libs.plugins.kover) apply false
}

repositories { mavenCentral() }

val scenario = providers.gradleProperty("integration.scenario").get()
if (scenario == "workers") apply(plugin = "org.jetbrains.kotlinx.kover")

kotlin {
    jvm()
    if (scenario == "cross-target") macosArm64()

    sourceSets {
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            if (scenario != "junit4") {
                runtimeOnly(libs.junit.engine)
                runtimeOnly(libs.junit.launcher)
            }
        }
    }
}

if (scenario == "workers") {
    val generateStamp = tasks.register("generateStamp") {
        val directory = layout.buildDirectory.dir("generated/stamp")
        outputs.dir(directory).withPropertyName("stamp")
        outputs.upToDateWhen { false }
        doLast { directory.get().file("Stamp.kt").asFile.writeText("internal const val STAMP = \"${System.nanoTime()}\"\n") }
    }
    kotlin.sourceSets.named("jvmMain") { kotlin.srcDir(generateStamp) }
    val startService = tasks.register("startService") {
        outputs.upToDateWhen { false }
        doLast { logger.lifecycle("Started the service") }
    }
    tasks.named("jvmTest") { dependsOn(startService) }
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
        "workers" -> doFirst { check(allJvmArgs.none { "kover" in it }) { "Kover would lock its result file" } }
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
