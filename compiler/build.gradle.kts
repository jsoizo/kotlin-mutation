import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
    signing
}

group = rootProject.group
version = rootProject.version

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

val bundled = configurations.create("bundled") {
    isTransitive = false
    isCanBeConsumed = false
}
configurations.compileOnly { extendsFrom(bundled) }
configurations.testImplementation { extendsFrom(bundled) }

dependencies {
    bundled(libs.kotlinx.serialization.core)
    bundled(libs.kotlinx.serialization.json)
    compileOnly(libs.kotlin.compiler)
    testImplementation(libs.kotlin.compiler)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.api)
    testRuntimeOnly(libs.junit.engine)
    testRuntimeOnly(libs.junit.launcher)
}

val runtimeResources = "com/jsoizo/mutation/runtime"

publishing.repositories.maven {
    name = "compiler"
    url = uri(rootProject.layout.buildDirectory.dir("compiler-repo"))
}

val signingKey = providers.gradleProperty("centralSigningKey")
if (signingKey.isPresent) {
    signing {
        useInMemoryPgpKeys(signingKey.get(), providers.gradleProperty("centralSigningPassword").orNull)
        sign(publishing.publications)
    }
}

fun publishCompiler(line: String, jar: TaskProvider<Jar>) {
    val suffix = line.replace(".", "")
    val module = "kotlin-mutation-compiler-$line"
    val sources = tasks.register<Jar>("sourcesJarKotlin$suffix") {
        archiveBaseName.set(module)
        archiveClassifier.set("sources")
        from(sourceSets.main.map { it.allSource })
    }
    val docs = tasks.register<Jar>("docsJarKotlin$suffix") {
        archiveBaseName.set(module)
        archiveClassifier.set("javadoc")
        from(rootProject.file("docs/compiler-plugin.md"), rootProject.file("docs/mutations.md"))
    }
    publishing.publications.register<MavenPublication>("kotlin$suffix") {
        artifactId = module
        artifact(jar)
        artifact(sources)
        artifact(docs)
        pom {
            name.set("Kotlin Mutation compiler plugin for Kotlin $line")
            description.set("Kotlin compiler plugin that instruments Kotlin code for mutation testing.")
            url.set("https://github.com/jsoizo/kotlin-mutation")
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
                url.set("https://github.com/jsoizo/kotlin-mutation")
                connection.set("scm:git:https://github.com/jsoizo/kotlin-mutation.git")
                developerConnection.set("scm:git:ssh://git@github.com/jsoizo/kotlin-mutation.git")
            }
        }
    }
}

val releaseVersion = version.toString()
val mavenGroupPath = group.toString().replace('.', '/')
tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Assemble signed compiler plugin publications for the Central Publisher Portal."
    dependsOn("publishAllPublicationsToCompilerRepository")
    from(rootProject.layout.buildDirectory.dir("compiler-repo")) {
        include("$mavenGroupPath/kotlin-mutation-compiler-*/$releaseVersion/*")
        exclude("**/*.asc.*")
    }
    archiveFileName.set("kotlin-mutation-compiler-$releaseVersion.zip")
    destinationDirectory.set(layout.buildDirectory.dir("central"))
    val hasSigningKey = signingKey.isPresent
    doFirst {
        check(!releaseVersion.endsWith("-SNAPSHOT")) { "Set a release version in gradle/libs.versions.toml." }
        check(hasSigningKey) { "Set centralSigningKey to generate signed publications." }
    }
}

// The compiler loads each plugin jar without resolving its dependencies
fun Jar.bundleDependencies() {
    from({ bundled.map(::zipTree) }) { exclude("META-INF/**") }
}

/** `-Psample.kotlinVersion` replaces [defaultVersion] if it belongs to the same line, such as 2.3.10 for 2.3.21. */
fun testWithKotlin(
    defaultVersion: String,
    pluginJar: TaskProvider<Jar>,
    pluginClasses: FileCollection,
): Test.() -> Unit {
    val line = defaultVersion.substringBeforeLast('.')
    val version = providers.gradleProperty("sample.kotlinVersion").orNull?.takeIf { it.startsWith("$line.") } ?: defaultVersion
    val suffix = line.replace(".", "")
    val runtime = configurations.create("testRuntime$suffix") {
        isCanBeConsumed = false
        extendsFrom(configurations.testImplementation.get(), configurations.testRuntimeOnly.get())
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        resolutionStrategy.force("${libs.kotlin.compiler.get().module}:$version")
    }
    // The tests themselves need the newest stdlib, so the programs that they compile get their own
    val stdlib = configurations.create("testStdlib$suffix") {
        isCanBeConsumed = false
        isTransitive = false
    }
    dependencies.add(stdlib.name, "org.jetbrains.kotlin:kotlin-stdlib:$version")
    val runtimeSources = layout.projectDirectory.dir("src/main/resources/$runtimeResources")
    val examples = layout.projectDirectory.dir("src/test/examples")

    return {
        useJUnitPlatform()
        maxParallelForks = 4
        testLogging.exceptionFormat = TestExceptionFormat.FULL
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = files(sourceSets.test.get().output, pluginClasses, runtime)
        inputs.files(pluginJar, stdlib)
        inputs.dir(runtimeSources)
        inputs.dir(examples)
        systemProperty("kotlinVersion", version)
        systemProperty("compilerPlugin", pluginJar.get().archiveFile.get().asFile.path)
        systemProperty("runtimeSources", runtimeSources.asFile.path)
        systemProperty("examples", examples.asFile.path)
        doFirst { systemProperty("testedStdlib", stdlib.singleFile.path) }
    }
}

val currentLine = libs.versions.kotlin.get().substringBeforeLast('.')
tasks.jar {
    archiveFileName.set("compiler-$currentLine.jar")
    bundleDependencies()
    from(rootProject.file("LICENSE")) { into("META-INF") }
}
publishCompiler(currentLine, tasks.jar)
val useCurrentKotlin = testWithKotlin(libs.versions.kotlin.get(), tasks.jar, sourceSets.main.get().output)
tasks.test(useCurrentKotlin)
tasks.register<Test>("updateExamples") {
    group = "verification"
    description = "Rewrite the lists of mutants in src/test/examples and check the examples."
    useCurrentKotlin()
    filter.includeTestsMatching("*.ExamplesTest")
    filter.includeTestsMatching("*.SkippedMutantsTest")
    systemProperty("updateExamples", true)
    outputs.upToDateWhen { false }
}

for (version in listOf(libs.versions.kotlin23.get(), libs.versions.kotlin24.get())) {
    val line = version.substringBeforeLast('.')
    val suffix = line.replace(".", "")
    val compiler = configurations.create("compiler$suffix") {
        isCanBeConsumed = false
    }
    dependencies.add(compiler.name, libs.kotlin.compiler.get().module.toString() + ":" + version)

    val classes = layout.buildDirectory.dir("classes/compiler-$line")
    val compile = tasks.register<JavaExec>("compileKotlin$suffix") {
        val sources = fileTree("src/main/kotlin") { include("**/*.kt") }
        inputs.files(sources)
        outputs.dir(classes)
        classpath = compiler
        inputs.files(bundled)
        mainClass.set("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
        doFirst {
            classes.get().asFile.deleteRecursively()
            args("-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", (classpath + bundled).asPath)
            args("-d", classes.get().asFile.absolutePath)
            args(sources.files.sorted().map { it.absolutePath })
        }
    }
    val pluginJar = tasks.register<Jar>("jarKotlin$suffix") {
        archiveFileName.set("compiler-$line.jar")
        from(compile)
        from("src/main/resources")
        bundleDependencies()
        from(rootProject.file("LICENSE")) { into("META-INF") }
    }
    publishCompiler(line, pluginJar)

    val useKotlin = testWithKotlin(version, pluginJar, files(compile))
    val test = tasks.register<Test>("testKotlin$suffix") { useKotlin() }
    tasks.check { dependsOn(test) }
}
