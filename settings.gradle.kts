pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/")
    }
    plugins {
        // One Loom for every Fabric variant: the remapping plugin for obfuscated Minecraft
        // (1.21.11 and older) and the plain plugin for unobfuscated Minecraft (26.1+).
        id("net.fabricmc.fabric-loom-remap") version "1.20.2"
        id("net.fabricmc.fabric-loom") version "1.20.2"
    }
}

rootProject.name = "FeastAndFamine"

// Feast and Famine ships ONE jar, built the way HungerBridge's is (see build.gradle, task
// universalJar). Its parts:
//   common            loader-independent core (engine, configuration, commands, display, webhooks)
//   paper             Paper / Purpur / Folia plugin, compiled once against the oldest supported Paper API
//   fabric:mc1_21_1   Fabric runtime for Minecraft 1.21.1 (intermediary names, Loom remap)
//   fabric:mc1_21_11  Fabric runtime for Minecraft 1.21.11 (intermediary names, Loom remap)
//   fabric:mc26       Fabric runtime for Minecraft 26.1.2 - 26.3 (Mojang names, not obfuscated)
//   fabric:mc26_4     Fabric runtime for Minecraft 26.4.x (new command and suggestion API)
// The Fabric runtimes are nested jars; Fabric Loader picks the one matching the game.
//
// -Pfaf.commonOnly configures only :common (no Minecraft download), for its unit tests.
include("common")

if (!providers.gradleProperty("faf.commonOnly").isPresent) {
    include("paper")
    include("fabric:mc1_21_1")
    include("fabric:mc1_21_11")
    include("fabric:mc26")
    include("fabric:mc26_4")
}
