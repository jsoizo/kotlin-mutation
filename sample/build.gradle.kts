plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.mutation)
}

repositories {
    exclusiveContent {
        forRepository { maven { url = uri(rootDir.resolve("../build/compiler-repo")) } }
        filter { includeModuleByRegex("""com\.jsoizo""", "kotlin-mutation-compiler-.*") }
    }
    mavenCentral()
}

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

mutation {
    // Only this test detects the removal of sort() in boardingOrder, so that mutation survives
    excludedTests.add("sample.LongPassengerListTest")
    excludedCalls.add("kotlin.check")
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

val jvmMain = kotlin.targets.getByName("jvm").compilations.getByName("main")
val runCoatCheck = tasks.register<JavaExec>("runCoatCheck") {
    mainClass.set("sample.CoatCheckKt")
    classpath(jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
}
tasks.named("jvmTest") { dependsOn(runCoatCheck) }
