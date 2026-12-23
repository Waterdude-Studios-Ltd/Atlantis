import java.util.Properties

plugins {
    `kotlin-dsl`
    `maven-publish`
}

val atlantis = Properties().apply {
    listOf("../gradle.properties", "../versions/1.21.1/gradle.properties").forEach { path ->
        file(path).reader().use { reader -> Properties().apply { load(reader) }.forEach { (key, value) -> if (value.toString().isNotBlank()) put(key, value) } }
    }
}

fun atlantis(key: String): String = requireNotNull(atlantis.getProperty(key)) { "Missing '$key' in Atlantis' gradle.properties" }

val moddevgradle = atlantis("build.moddevgradle")

group = "${atlantis("mod.group")}.atlantis"
version = atlantis("mod.version")

repositories {
    gradlePluginPortal()
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

dependencies {
    implementation("net.fabricmc:fabric-loom:${atlantis("build.loom")}")
    implementation("net.neoforged:moddev-gradle:$moddevgradle")
    implementation("com.github.mwiede:jsch:0.2.16")
    implementation("org.ow2.asm:asm-tree:9.8")
    implementation("org.ow2.asm:asm-analysis:9.8")
    implementation("com.electronwill.night-config:toml:3.8.3")
    implementation("org.apache.maven:maven-artifact:3.8.5") {
        isTransitive = false
    }
    compileOnly("org.jspecify:jspecify:1.0.0")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

gradlePlugin {
    plugins {
        create("addon") {
            id = "de.waterdu.atlantis.addon"
            displayName = "Atlantis Addon"
            description = "Builds and runs addons, mods loaded by Atlantis' Trident loader."
            implementationClass = "de.waterdu.atlantis.addon.gradle.AddonPlugin"
        }
        create("permissions") {
            id = "de.waterdu.atlantis.permissions"
            displayName = "Atlantis Permissions"
            description = "Writes the permission manifest that Atlantis reads to register the permission nodes of a mod."
            implementationClass = "de.waterdu.atlantis.addon.gradle.PermissionsPlugin"
        }
        create("lang") {
            id = "de.waterdu.atlantis.lang"
            displayName = "Atlantis Lang"
            description = "Writes the class of typed lang entries from the lang file that Atlantis reads for a mod."
            implementationClass = "de.waterdu.atlantis.addon.gradle.LangPlugin"
        }
        create("addonSettings") {
            id = "de.waterdu.atlantis.addon.settings"
            displayName = "Atlantis Addon Settings"
            description = "Selects the platforms and integrations that an addon gets runs for, and adds the run projects that they need."
            implementationClass = "de.waterdu.atlantis.addon.gradle.runs.AddonSettingsPlugin"
        }
    }
}

val generateVersions = tasks.register<WriteProperties>("generateVersions") {
    destinationFile = layout.buildDirectory.file("generated/addon/de/waterdu/atlantis/addon/gradle/versions.properties")
    property("atlantis", atlantis("mod.version"))
    property("group", "${atlantis("mod.group")}.atlantis")
    property("java", atlantis("java.version"))
    property("minecraft", atlantis("minecraft_version"))
    property("parchment", atlantis("deps.parchment"))
    property("fabricLoader", atlantis("deps.fabric_loader"))
    property("fabricApi", atlantis("deps.fabric_api"))
    property("neoforge", atlantis("deps.neoforge"))
    property("moddevgradle", moddevgradle)
    property("pixelmon", atlantis("pixelmon_version"))
    property("cobblemon", atlantis("cobblemon_version"))
    property("kotlinForForge", atlantis("kotlin_for_forge_version"))
    property("arclightRelease", atlantis("arclight_release"))
    property("arclightBuild", atlantis("arclight_build"))
    property("vault", atlantis("vault_plugin_version"))
    property("essentialsx", atlantis("essentialsx_version"))
    property("arclightNeoforgeSha256", atlantis("arclight_neoforge_sha256"))
    property("arclightFabricSha256", atlantis("arclight_fabric_sha256"))
    property("vaultSha256", atlantis("vault_plugin_sha256"))
    property("essentialsxSha256", atlantis("essentialsx_sha256"))
    property("pixelmonSha256", atlantis("pixelmon_sha256"))
}

sourceSets.test {
    java.srcDir("src/syncedExamples/java")
    kotlin.srcDir("src/sharedTest/kotlin")
    kotlin.srcDir("src/syncedExamples/kotlin")
}

/**
 * Copies the scan of `Synced` declarations from `common`, so that the build of an addon reads them with the same code
 * as Atlantis at runtime.
 */
val copySyncedScan = tasks.register<Sync>("copySyncedScan") {
    from("../common/src/main/java") {
        include("de/waterdu/atlantis/network/internal/SyncedScan.java")
    }
    into(layout.buildDirectory.dir("generated/syncedScan"))
}

sourceSets.main {
    java.srcDir(copySyncedScan)
    kotlin.srcDir("src/shared/kotlin")
    resources.srcDir(generateVersions.map { layout.buildDirectory.dir("generated/addon").get() })
}

java {
    withSourcesJar()
}

tasks.test {
    useJUnitPlatform()
}

/**
 * `kotlin-dsl` compiles a SAM conversion to a class. The test classes are compiled as those of an addon, with
 * `invokedynamic`, because the permission scanner reads such classes.
 */
tasks.compileTestKotlin {
    compilerOptions.freeCompilerArgs.add("-Xsam-conversions=indy")
}

val functionalTest: SourceSet = sourceSets.create("functionalTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations.named(functionalTest.implementationConfigurationName) { extendsFrom(configurations.testImplementation.get()) }
configurations.named(functionalTest.runtimeOnlyConfigurationName) { extendsFrom(configurations.testRuntimeOnly.get()) }
gradlePlugin.testSourceSets(functionalTest)

val functionalRepository = layout.buildDirectory.dir("functional-repo")

tasks.register<Test>("functionalTest") {
    group = "verification"
    description = "Runs the TestKit tests, which build addons with the plugin as published."
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    useJUnitPlatform()
    dependsOn("publishAllPublicationsToFunctionalTestRepository")
    shouldRunAfter(tasks.test)
    maxParallelForks = 1
    inputs.dir(functionalRepository)
    systemProperty("addon.functional.repository", functionalRepository.get().asFile.absolutePath)
    systemProperty("addon.functional.version", version.toString())
    systemProperty("addon.functional.testKit", layout.projectDirectory.dir(".gradle/testkit").asFile.absolutePath)
    systemProperty("addon.functional.projects", layout.buildDirectory.dir("functional-projects").get().asFile.absolutePath)
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name = "Atlantis Addon Gradle plugin"
            description = "Builds and runs addons, mods loaded by Atlantis' Trident loader."
            url = atlantis("mod.homepage")
            licenses {
                atlantis("mod.license").split(",").map { it.trim() }.forEach { license ->
                    license { name = license }
                }
            }
            developers {
                developer { name = atlantis("mod.author") }
            }
            scm {
                url = atlantis("mod.github")
            }
        }
    }
    repositories {
        maven(layout.projectDirectory.dir("../build/maven-staging")) { name = "Staging" }
        maven(functionalRepository.get()) { name = "FunctionalTest" }
    }
}
