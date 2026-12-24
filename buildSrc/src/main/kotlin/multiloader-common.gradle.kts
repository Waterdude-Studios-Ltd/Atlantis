import de.waterdu.atlantis.addon.gradle.permissions.registerPermissionManifest

plugins {
    id("java")
    id("idea")
    id("java-library")
}

registerPermissionManifest()

version = "${loader}-${commonMod.version}+mc${stonecutterBuild.current.version}"

base {
    archivesName = commonMod.id
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(commonProject.prop("java.version")!!)
}

repositories {
    mavenCentral()
    mavenLocal()
    maven("https://libraries.minecraft.net")
    maven("https://plugins.gradle.org/m2/")
    maven("https://maven.fabricmc.net/")
    maven("https://maven.neoforged.net/releases/")
    exclusiveContent {
        forRepository {
            maven("https://repo.spongepowered.org/repository/maven-public") { name = "Sponge" }
        }
        filter { includeGroupAndSubgroups("org.spongepowered") }
    }
    exclusiveContent {
        forRepositories(
            maven("https://maven.parchmentmc.org") { name = "ParchmentMC" },
            maven("https://maven.minecraftforge.net/") { name = "MinecraftForge" }
        )
        filter { includeGroup("org.parchmentmc.data") }
    }
    maven("https://www.cursemaven.com")
    maven("https://api.modrinth.com/maven") {
        name = "Modrinth"
        content {
            includeGroup("maven.modrinth")
        }
    }
    maven("https://maven.terraformersmc.com/releases/") { name = "TerraformersMC" }
    maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
    maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
    maven("https://thedarkcolour.github.io/KotlinForForge/")
    maven("https://jitpack.io")
    maven("https://waterdu.de/maven") { content { includeGroupAndSubgroups("de.waterdu") } }
    maven("https://hub.spigotmc.org/nexus/repository/public/")
    maven("https://maven.impactdev.net/repository/development/")
    exclusiveContent {
        forRepositories(maven("https://maven.impactdev.net/repository/development/") { name = "ImpactDev" })
        filter {
            includeGroup("com.cobblemon")
            includeGroup("net.impactdev.impactor.api")
        }
    }
    exclusiveContent {
        forRepositories(maven("https://maven.envyware.co.uk/releases") { name = "EnvyWare" })
        filter { includeGroup("com.envyful.papi") }
    }

    ivy {
        setUrl("https://download.nodecdn.net/containers/reforged/universal/release")
        metadataSources {
            artifact()
            gradleMetadata()
        }
        patternLayout {
            artifact("[artifact].[ext]")
        }
    }

    flatDir {
        val libsDir = rootProject.file("libs").apply { mkdirs() }
        val localLibs = file("${System.getProperty("user.home")}/Code/Libraries")
        val envLibs = System.getenv("LIBRARIES_DIR")?.let { file(it) }
        dirs(listOfNotNull(libsDir, localLibs.takeIf { it.exists() }, envLibs?.takeIf { it.exists() }))
    }
}

tasks {

    processResources {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        val expandProps = mapOf(
            "javaVersion" to commonMod.propOrNull("java.version"),
            "modId" to commonMod.id,
            "modName" to commonMod.name,
            "modVersion" to commonMod.version,
            "modGroup" to commonMod.group,
            "modAuthor" to commonMod.author,
            "modDescription" to commonMod.description,
            "modLicense" to commonMod.license,
            "modGitHub" to commonMod.github,
            "modHomepage" to commonMod.homepage,
            "modUpdatesUrl" to commonMod.updatesUrl,
            "minecraftVersion" to commonMod.propOrNull("minecraft_version"),
            "minecraftVersionRange" to commonMod.propOrNull("minecraft_version_range"),
            "neoForgeVersionRange" to commonMod.propOrNull("neoforge_version_range"),
            "fabricLoaderVersion" to (commonMod.depOrNull("fabric_loader") ?: commonMod.depOrNull("fabric-loader")),
            "fabricLoaderMinVersion" to (commonMod.depOrNull("fabric_loader_min") ?: commonMod.depOrNull("fabric_loader") ?: commonMod.depOrNull("fabric-loader")),
            "fabricApiVersion" to (commonMod.depOrNull("fabric_api") ?: commonMod.depOrNull("fabric-api")),
            "neoForgeVersion" to commonMod.depOrNull("neoforge"),
            "forgeVersion" to commonMod.depOrNull("forge"),
            // "yaclVersion" to commonMod.depOrNull("yacl"),
            "modMenuVersion" to commonMod.depOrNull("modmenu")
        ).filterValues { it?.isNotEmpty() == true }.mapValues { (_, v) -> v!! }

        val quotedExpandProps = expandProps.mapValues { (_, v) -> escapeQuoted(v) }

        filesMatching(listOf("META-INF/mods.toml", "META-INF/neoforge.mods.toml", "pack.mcmeta", "fabric.mod.json", "*.mixins.json")) {
            expand(quotedExpandProps)
        }

        inputs.properties(expandProps)
    }
}

tasks.named("processResources") {
    dependsOn(":common:${commonMod.propOrNull("minecraft_version")}:stonecutterGenerate")
}

/*
 * Fletching Table (0.1.0-alpha.13 and alpha.14) adds build/generated/ksp to every ProcessResources task with
 * inputs.dir, which fails when the folder is missing. No task declares the folder as an output: KSP makes it only when
 * it runs. When KSP generates nothing, it has no outputs, so after clean it is up to date, does not run, and the folder
 * stays missing. This task makes the folder before each ProcessResources task.
 */
pluginManager.withPlugin("com.google.devtools.ksp") {
    val kspOutput = layout.buildDirectory.dir("generated/ksp")
    val createKspOutput = tasks.register("createKspOutput") {
        description = "Creates build/generated/ksp, which Fletching Table needs as an input of each ProcessResources task."
        doLast {
            kspOutput.get().asFile.mkdirs()
        }
    }
    tasks.withType<ProcessResources>().configureEach {
        dependsOn(createKspOutput)
    }
}

/**
 * The KSP tasks of the source sets that use the output of `gametest`. They run after `gametestClasses`, so
 * `processGametestResources` must not wait for them.
 */
val integrationKspTasks = setOf("kspPixelmonGametestKotlin", "kspCobblemonGametestKotlin")

tasks.withType<ProcessResources>().matching { it.name != "processResources" }.configureEach {
    val sourceSetName = name.removePrefix("process").removeSuffix("Resources").replaceFirstChar { it.lowercase() }
    val mainResources = layout.buildDirectory.dir("resources/main").get().asFile
    val generatedKsp = layout.buildDirectory.dir("generated/ksp").get().asFile
    val ownKsp = generatedKsp.resolve(sourceSetName)
    exclude { it.file.startsWith(mainResources) || (it.file.startsWith(generatedKsp) && !it.file.startsWith(ownKsp)) }
    val laterTasks = if (sourceSetName == "gametest") integrationKspTasks else emptySet()
    mustRunAfter(tasks.matching { it.name.startsWith("ksp") && it.name !in laterTasks })
}

val mockitoAgent: Configuration by configurations.creating

dependencies {
    "testImplementation"(platform("org.junit:junit-bom:5.11.4"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testImplementation"("org.assertj:assertj-core:3.27.3")
    "testImplementation"("org.mockito:mockito-core:5.15.2")
    mockitoAgent("org.mockito:mockito-core:5.15.2") {
        isTransitive = false
    }
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-javaagent:${mockitoAgent.singleFile.absolutePath}", "-Xshare:off")
    })
}

tasks.withType<Test>().matching { it.name != "integrationTest" }.configureEach {
    jvmArgs(offlineArguments)
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration")
    }
}

tasks.register<Test>("integrationTest") {
    description = "Runs tests tagged 'integration'."
    group = "verification"
    val test = tasks.named<Test>("test").get()
    testClassesDirs = test.testClassesDirs
    classpath = test.classpath
    useJUnitPlatform {
        includeTags("integration")
    }

    val requireDocker = System.getenv("CI") == "true"
    addTestListener(object : TestListener {

        /**
         * Fails the task on CI if tests were skipped, because Testcontainers skips them without an error if it cannot use
         * Docker.
         *
         * @param suite the suite that ended
         * @param result the result of the suite
         */
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (requireDocker && suite.parent == null && result.skippedTestCount > 0) {
                throw GradleException("${result.skippedTestCount} integration tests were skipped, because Testcontainers found no usable Docker")
            }
        }

        /**
         * Does nothing.
         *
         * @param suite the suite that starts
         */
        override fun beforeSuite(suite: TestDescriptor) {}

        /**
         * Does nothing.
         *
         * @param testDescriptor the test that starts
         */
        override fun beforeTest(testDescriptor: TestDescriptor) {}

        /**
         * Does nothing.
         *
         * @param testDescriptor the test that ended
         * @param result the result of the test
         */
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
    })
}

/**
 * Escapes a value for a JSON string or a TOML basic string. Both formats use the same escapes for a backslash, a
 * double quote and control characters.
 *
 * @param value the value
 * @return the value, escaped to go between double quotes
 */
fun escapeQuoted(value: String): String = buildString(value.length) {
    for (c in value) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ' || c == '\u007f') append("\\u%04x".format(c.code)) else append(c)
        }
    }
}
