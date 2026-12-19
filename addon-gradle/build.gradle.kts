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

group = "${atlantis("mod.group")}.atlantis"
version = atlantis("mod.version")

repositories {
    gradlePluginPortal()
    mavenCentral()
    maven("https://maven.fabricmc.net/")
}

dependencies {
    implementation("net.fabricmc:fabric-loom:${atlantis("build.loom")}")
    implementation("com.github.mwiede:jsch:0.2.16")
    implementation("org.ow2.asm:asm-tree:9.8")
    implementation("org.ow2.asm:asm-analysis:9.8")
    implementation("com.electronwill.night-config:toml:3.8.3")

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
}

sourceSets.main {
    kotlin.srcDir("src/shared/kotlin")
    resources.srcDir(generateVersions.map { layout.buildDirectory.dir("generated/addon").get() })
}

java {
    withSourcesJar()
}

tasks.test {
    useJUnitPlatform()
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
    }
}
