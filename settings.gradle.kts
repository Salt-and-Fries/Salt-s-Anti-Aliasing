pluginManagement {
    repositories {
        maven { url = uri("https://maven.leclowndu93150.dev/releases") }
        maven {
            url = uri("https://nexus.gtnewhorizons.com/repository/public/")
            content { includeGroup("com.gtnewhorizons") }
        }
        gradlePluginPortal()
        mavenCentral()
        maven { url = uri("https://maven.fabricmc.net/") }
        maven { url = uri("https://maven.neoforged.net/releases") }
        maven { url = uri("https://repo.spongepowered.org/repository/maven-public/") }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.9.0"
    id("dev.prism.settings") version "0.7.1"
}

rootProject.name = "Salts Anti Aliasing"

include(":vulkanmod")
project(":vulkanmod").projectDir = file("versions/vulkanmod")

prism {
    sharedCommon("versions/common")

    val modern = providers.gradleProperty("built_in_vulkan_targets").get().split(",")
    val selected = providers.gradleProperty("ciMinecraft").orNull
    val legacy = (groovy.json.JsonSlurper().parse(
        settingsDir.resolve("versions/vulkanmod/compatibility/official-targets.json")) as List<*>)
        .map { (it as Map<*, *>)["minecraft"].toString() }
    require(selected == null || selected in modern || selected in legacy) { "Unknown Minecraft target: $selected" }

    // Limit Loom setup in each matrix job. Release builds configure the entire project.
    for (minecraftVersion in (if (selected == null) legacy + modern else listOf(selected))) {
        version(minecraftVersion) { common(); fabric() }
    }
}
