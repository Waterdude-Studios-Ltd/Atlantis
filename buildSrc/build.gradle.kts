import java.util.Properties

plugins {
    `kotlin-dsl`
    kotlin("jvm") version "2.2.0"
}

val atlantis = Properties().apply { file("../gradle.properties").reader().use { load(it) } }
val loomVersion: String = atlantis.getProperty("build.loom")
val moddevgradleVersion: String = atlantis.getProperty("build.moddevgradle")

repositories {
    mavenCentral()
    gradlePluginPortal()
    maven("https://maven.fabricmc.net/")
    maven("https://maven.neoforged.net/releases/")
    maven("https://maven.kikugie.dev/snapshots")
    maven("https://maven.kikugie.dev/releases")
}

dependencies {
    implementation("dev.kikugie:stonecutter:0.7")
    implementation("net.fabricmc:fabric-loom:$loomVersion")
    implementation("net.neoforged.moddev:net.neoforged.moddev.gradle.plugin:$moddevgradleVersion")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20-Beta1")
    implementation("com.github.mwiede:jsch:0.2.16")
    implementation("org.ow2.asm:asm-tree:9.8")
    implementation("org.ow2.asm:asm-analysis:9.8")
    implementation("com.electronwill.night-config:toml:3.8.3")
    implementation("com.google.code.gson:gson:${atlantis.getProperty("gson_version")}")
    implementation("org.apache.maven:maven-artifact:3.8.5") {
        isTransitive = false
    }

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

sourceSets.test {
    kotlin.srcDir("../addon-gradle/src/sharedTest/kotlin")
}

sourceSets.main {
    kotlin.srcDir("../addon-gradle/src/shared/kotlin")
    kotlin.srcDir("src/games/kotlin")
}
