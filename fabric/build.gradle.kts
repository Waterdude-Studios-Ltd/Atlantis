import org.gradle.kotlin.dsl.kotlin

plugins {
    `multiloader-loader`
    id("fabric-loom")
    kotlin("jvm")
    id("com.google.devtools.ksp") version "2.3.12"
    id("dev.kikugie.fletching-table.fabric") version "0.1.0-alpha.14"
    `multiloader-arclight`
}

stonecutter {

}

java {
    withSourcesJar()
}

publishAtlantis("atlantis-fabric", sources = "remapSourcesJar", bundled = "include", api = adventureLibraries)
offerLoaderJar("remapJar")

dependencies {
    minecraft("com.mojang:minecraft:${commonMod.mc}")
    mappings(loom.layered {
        officialMojangMappings()
        commonMod.depOrNull("parchment")?.let { parchmentVersion ->
            parchment("org.parchmentmc.data:parchment-${commonMod.mc}:$parchmentVersion@zip")
        }
    })

    modImplementation("net.fabricmc:fabric-loader:${commonMod.dep("fabric_loader")}")
    testImplementation("net.fabricmc:fabric-loader-junit:${commonMod.dep("fabric_loader")}")
    testCompileOnly("org.jspecify:jspecify:1.0.0")
    modApi("net.fabricmc.fabric-api:fabric-api:${commonMod.dep("fabric_api")}+${commonMod.mc}")

    // Required dependencies
    modImplementation("com.terraformersmc:modmenu:${commonMod.dep("modmenu")}")
    modImplementation(include("me.lucko:fabric-permissions-api:0.3.1")!!)

    listOf(
        "com.github.ben-manes.caffeine:caffeine:3.2.4",
        "com.electronwill.night-config:core:3.8.3",
        "com.electronwill.night-config:toml:3.8.3",
        "io.github.classgraph:classgraph:4.8.197",
        "com.zaxxer:HikariCP:4.0.3",
        "com.mysql:mysql-connector-j:${property("mysql_version")}",
        "io.lettuce:lettuce-core:6.2.3.RELEASE",
        "io.projectreactor:reactor-core:3.4.27",
        "org.reactivestreams:reactive-streams:1.0.4",
        "net.fabricmc:tiny-remapper:0.11.1",
        "net.fabricmc:mapping-io:0.7.1",
        "org.apache.maven:maven-artifact:3.8.5",
    ).plus(adventureLibraries).forEach { library ->
        include(implementation(library) {
            isTransitive = false
        }!!)
    }
}

sourceSets.test {
    val commonTests = rootProject.file("common/src/test/java")
    java.srcDir(commonTests)
    java.exclude { !it.isDirectory && it.file.startsWith(commonTests) && !it.file.startsWith(commonTests.resolve("de/waterdu/atlantis/test")) }
}

fabricApi {
    configureTests {
        createSourceSet = true
        modId = "atlantis_test"
        enableGameTests = true
        enableClientGameTests = false
        eula = true
    }
}

val cobblemonGametest: SourceSet = sourceSets.create("cobblemonGametest") {
    val main = sourceSets.main.get()
    val gametest = sourceSets.getByName("gametest")
    compileClasspath += main.compileClasspath + main.output + gametest.output
    runtimeClasspath += main.runtimeClasspath + main.output + gametest.output
}

/**
 * Whether this build runs the GameTests of the Cobblemon integration. Loom remaps each mod dependency when it configures
 * the project, so only such a build gets the Fabric jar of Cobblemon.
 */
val runsCobblemonGameTest = gradle.startParameter.taskNames.any { it.substringAfterLast(":") == "runCobblemonGameTest" }

if (runsCobblemonGameTest) {
    loom.createRemapConfigurations(cobblemonGametest)
    dependencies {
        "modCobblemonGametestRuntimeOnly"("com.cobblemon:fabric:${commonMod.cobblemon}") {
            exclude(group = "net.fabricmc", module = "fabric-loader")
        }
    }
}

loom {
    mixin {
        useLegacyMixinAp = false
    }
    accessWidenerPath = rootProject.file("common/src/main/resources/atlantis.accesswidener")

    interfaceInjection {
        enableDependencyInterfaceInjection = true
    }

    mods {
        register(commonMod.id) {
            sourceSet(sourceSets.main.get())
        }
        register("atlantis_cobblemon_test") {
            sourceSet(cobblemonGametest)
        }
    }

    runs {
        if (runsCobblemonGameTest) {
            register("cobblemonGameTest") {
                server()
                source(cobblemonGametest)
                runDir("build/run/cobblemonGameTest")
                property("fabric-api.gametest")
                property("atlantis.test.shared", "false")
                ideConfigGenerated(false)
            }
        }
        register("refusedWorldServer") {
            server()
            runDir("build/run/refusedWorld")
            ideConfigGenerated(false)
        }
        register("refusedRegistryServer") {
            server()
            runDir("build/run/refusedRegistry")
            ideConfigGenerated(false)
        }
        getByName("client") {
            client()
            configName = "Fabric Client"
            ideConfigGenerated(true)
        }
        getByName("server") {
            server()
            configName = "Fabric Server"
            ideConfigGenerated(true)
        }
    }
}

afterEvaluate {
    tasks.test {
        setDependsOn(dependsOn.filterNot { dependency ->
            when (dependency) {
                is Task -> dependency.name == "runGameTest"
                is TaskProvider<*> -> dependency.name == "runGameTest"
                is String -> dependency.endsWith("runGameTest")
                else -> false
            }
        })
    }
}

val addonEarlyFixture = configurations.named("addonEarlyFixture")
val addonRefusedFixture = configurations.named("addonRefusedFixture")
val addonClientFixture = configurations.named("addonClientFixture")
val addonLeftoutFixture = configurations.named("addonLeftoutFixture")
val addonFailedFixture = configurations.named("addonFailedFixture")
val addonFailedRegistryFixture = configurations.named("addonFailedRegistryFixture")

/**
 * The class load log of the GameTest server, in its run folder. `ClientPartGameTest` reads it to check that the server
 * loads no client class of Atlantis. The log does not rotate (`filecount=0`), so it holds the lines of the start.
 */
val CLASS_LOAD_LOG = "class-load.log"

tasks.withType<JavaExec>().matching { it.name == "runGameTest" || it.name == "runCobblemonGameTest" }.configureEach {
    jvmArgs(offlineArguments)
}

tasks.withType<JavaExec>().matching { it.name == "runGameTest" }.configureEach {
    val runDir = layout.buildDirectory.dir("run/gameTest")
    val earlyFixture = addonEarlyFixture.get()
    val refusedFixture = addonRefusedFixture.get()
    val clientFixture = addonClientFixture.get()
    val leftoutFixture = addonLeftoutFixture.get()
    val failedFixture = addonFailedFixture.get()
    dependsOn(earlyFixture, refusedFixture, clientFixture, leftoutFixture, failedFixture)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-Datlantis.trident.dev=" + earlyFixture.files.joinToString(File.pathSeparator),
            "-Datlantis.trident.watch=false",
            "-Xlog:class+load=info:file=$CLASS_LOAD_LOG:uptime,level,tags:filecount=0",
            "-Datlantis.test.classLoadLog=" + runDir.get().asFile.resolve(CLASS_LOAD_LOG).absolutePath
        )
    })
    doFirst {
        runDir.get().asFile.let { dir ->
            listOf("config", "world", "ops.json", CLASS_LOAD_LOG).forEach { dir.resolve(it).deleteRecursively() }
            listOf(refusedFixture, clientFixture, leftoutFixture, failedFixture).forEach { fixture ->
                fixture.files.forEach { jar -> jar.copyTo(dir.resolve("config/atlantis/trident/${jar.name}")) }
            }
        }
    }
}

tasks.withType<JavaExec>().matching { it.name == "runRefusedWorldServer" }.configureEach {
    checkRefusedWorld(project.file("build/run/refusedWorld"), files(addonRefusedFixture, addonFailedFixture), REFUSED_ADDONS)
}

tasks.withType<JavaExec>().matching { it.name == "runRefusedRegistryServer" }.configureEach {
    checkRefusedRegistry(project.file("build/run/refusedRegistry"), files(addonFailedRegistryFixture), listOf("trident_failed_registry"))
}

tasks.withType<JavaExec>().matching { it.name == "runCobblemonGameTest" }.configureEach {
    group = "verification"
    description = "Runs the GameTests of the Cobblemon integration, with the Fabric jar of Cobblemon. Not part of check."
    dependsOn("${common.hierarchy}:cobblemonCodeTest")
    val runDir = layout.buildDirectory.dir("run/cobblemonGameTest")
    doFirst {
        runDir.get().asFile.let { dir ->
            listOf("config", "world").forEach { dir.resolve(it).deleteRecursively() }
            dir.mkdirs()
            dir.resolve("eula.txt").writeText("eula=true\n")
        }
    }
}
