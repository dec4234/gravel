pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // One source tree, one mod jar for each Minecraft version (https://stonecutter.kikugie.dev/)
    id("dev.kikugie.stonecutter") version "0.10.1"
    // Applies the remapping Loom on obfuscated versions (before 26.1) and the plain Loom on 26.1+
    id("dev.kikugie.loom-back-compat") version "0.4.4"
    // Downloads the Java toolchains (21 for 1.21.x, 25 for 26.x)
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

stonecutter {
    create(rootProject) {
        // The Minecraft versions Gravel builds for. The settings of each are in stonecutter.properties.toml.
        versions("1.21.1", "1.21.4", "1.21.8", "1.21.11", "26.1.2", "26.2", "26.3", "26.4", "26.4.1")
        // The version that the code in src/ is written for in git
        vcsVersion = "26.3"
    }
}

rootProject.name = "gravel"
include("mcp-server")
