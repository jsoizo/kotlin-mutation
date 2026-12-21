plugins {
    alias(libs.plugins.kotlin.jvm)
}

repositories { mavenCentral() }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)

dependencies {
    compileOnly(libs.kotlin.compiler)
}

val compilerPlugins = configurations.consumable("compilerPlugins")

val currentLine = libs.versions.kotlin.get().substringBeforeLast('.')
tasks.jar { archiveFileName.set("compiler-$currentLine.jar") }
artifacts.add(compilerPlugins.name, tasks.jar)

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
        mainClass.set("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler")
        doFirst {
            classes.get().asFile.deleteRecursively()
            args("-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath.asPath)
            args("-d", classes.get().asFile.absolutePath)
            args(sources.files.sorted().map { it.absolutePath })
        }
    }
    val pluginJar = tasks.register<Jar>("jarKotlin$suffix") {
        archiveFileName.set("compiler-$line.jar")
        from(compile)
        from("src/main/resources")
    }
    artifacts.add(compilerPlugins.name, pluginJar)
}
