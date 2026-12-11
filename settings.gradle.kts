pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/")
    }
}

rootProject.name = "FeastAndFamine"

// One Minecraft target is configured per invocation (each applies Loom, which is heavy).
// Select it with FAF_TARGET=<mc>-fabric (or a bare version), e.g. 26.3-fabric or 1.21.1.
// Without a target only :common is configured, which is enough for `./gradlew :common:test`.
// Same layout as HungerBridge (HB_TARGET); Feast and Famine is Fabric-only.
val raw = (System.getenv("FAF_TARGET") ?: "").trim()
val mc = raw.filter { it.isDigit() || it == '.' }.trim('.')
val active = if (mc.isEmpty()) null else "$mc-fabric"

include("common")

if (active != null) {
    val dir = file("fabric/versions/$active")
    require(dir.isDirectory) {
        "Unknown target '$active' (from FAF_TARGET='$raw'). Available: " +
            (file("fabric/versions").list()?.toList() ?: emptyList()).sorted()
    }
    println("Feast and Famine target: $active")
    include("fabric")
    include("fabric:versions:$active")
} else {
    println("Feast and Famine target: none (common only)")
}
