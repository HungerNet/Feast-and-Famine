plugins {
    id("net.fabricmc.fabric-loom")
}

// Fabric runtime for unobfuscated Minecraft 26.1.2 - 26.3 (Mojang names, no remapping).
// Compiled once against the oldest version of the range: the classes Feast and Famine uses are
// binary compatible across it. A Java 25 toolchain reads Minecraft 26's class files; the
// output stays Java 21 bytecode (root build.gradle).
apply(from = "../variant.gradle")

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

dependencies {
    minecraft("com.mojang:minecraft:26.1.2")
    implementation("net.fabricmc:fabric-loader:0.19.2")
}
