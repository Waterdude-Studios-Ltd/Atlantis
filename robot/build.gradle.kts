plugins {
    kotlin("jvm")
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
}

val copyRconClient = tasks.register<Sync>("copyRconClient") {
    description = "Copies the RCON client that this project shares with the build logic and the addon plugin."
    from(rootProject.file("addon-gradle/src/shared/kotlin")) {
        include("de/waterdu/atlantis/addon/gradle/RconClient.kt")
    }
    into(layout.buildDirectory.dir("generated/rcon"))
}

sourceSets.main {
    kotlin.srcDir(rootProject.file("buildSrc/src/games/kotlin"))
    kotlin.srcDir(copyRconClient)
}

dependencies {
    implementation("com.google.code.gson:gson:${property("gson_version")}")
    implementation("io.cucumber:cucumber-java:${property("cucumber_version")}")
    runtimeOnly("tools.jackson.core:jackson-databind:${property("jackson_version")}")
}
