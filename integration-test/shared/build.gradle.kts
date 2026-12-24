import java.time.Duration

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.mutation)
}

repositories { mavenCentral() }

val scenario = providers.gradleProperty("integration.scenario").get()

kotlin {
    jvm()
    if (scenario == "cross-target") macosArm64()

    sourceSets {
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            if (scenario != "repeated-junit4") {
                runtimeOnly(libs.junit.engine)
                runtimeOnly(libs.junit.launcher)
            }
        }
    }
}

tasks.named<Test>("jvmTest") {
    if (scenario == "repeated-junit4") useJUnit() else useJUnitPlatform()
    systemProperty("integration.scenario", scenario)
    systemProperty("integration.projectValue", providers.gradleProperty("integration.projectValue").get())
    systemProperty("integration.systemValue", providers.systemProperty("integration.systemValue").get())
    when (scenario) {
        "reset-environment" -> doFirst { setEnvironment(System.getenv()) }
        "post-test-failure" -> {
            val baselineCompleted = layout.projectDirectory.file("build/mutation/post-test-baseline").asFile
            val postTestRun = providers.gradleProperty("integration.postTestRun").get()
            doLast {
                check(baselineCompleted.createNewFile()) { "Fixture post-test action failed ($postTestRun)" }
            }
        }
        // Gradle runs a task once, so it does not keep the test listeners for another run
        "repeated-junit4" -> {
            val server = temporaryDir.resolve("server")
            systemProperty("integration.server", server.path)
            addTestListener(object : TestListener {
                override fun beforeSuite(suite: TestDescriptor) {
                    if (suite.parent == null) server.writeText("running")
                }

                override fun afterSuite(suite: TestDescriptor, result: TestResult) {
                    if (suite.parent == null) server.delete()
                }

                override fun beforeTest(testDescriptor: TestDescriptor) = Unit
                override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit
            })
        }
        // Shorter than the mutation time limit, so it would stop the runs of the later mutants
        "timeout" -> timeout = Duration.ofSeconds(15)
        "cross-target" -> dependsOn("compileKotlinMacosArm64")
    }
}
