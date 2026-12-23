plugins {
    alias(libs.plugins.kotlin.jvm)
}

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

val compilerPlugins = configurations.consumable("compilerPlugins")

// The compiler loads each plugin jar without resolving its dependencies
fun Jar.bundleDependencies() {
    from({ bundled.map(::zipTree) }) { exclude("META-INF/**") }
}

val currentLine = libs.versions.kotlin.get().substringBeforeLast('.')
tasks.jar {
    archiveFileName.set("compiler-$currentLine.jar")
    bundleDependencies()
}
artifacts.add(compilerPlugins.name, tasks.jar)
tasks.test {
    useJUnitPlatform()
    dependsOn(tasks.jar)
    systemProperty("compilerPlugin", tasks.jar.get().archiveFile.get().asFile.path)
    val runtimeSources = rootProject.layout.projectDirectory.dir("src/main/resources/com/jsoizo/mutation")
    inputs.dir(runtimeSources)
    systemProperty("runtimeSources", runtimeSources.asFile.path)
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
    }
    artifacts.add(compilerPlugins.name, pluginJar)
}
