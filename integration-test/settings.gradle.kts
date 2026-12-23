pluginManagement {
    repositories {
        maven { url = uri("../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
            providers.gradleProperty("sample.kotlinVersion").orNull?.let { version("kotlin", it) }
        }
    }
}

rootProject.name = "mutation-integration"
include(":shared", ":other")
