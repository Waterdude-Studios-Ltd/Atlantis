import org.gradle.kotlin.dsl.kotlin

plugins {
    `multiloader-loader`
    id("net.neoforged.moddev")
    kotlin("jvm")
    id("com.google.devtools.ksp") version "2.3.12"
    id("dev.kikugie.fletching-table.neoforge") version "0.1.0-alpha.13"
    `multiloader-arclight`
}

neoForge {
    enable {
        version = commonMod.dep("neoforge")
    }
}

java {
    withSourcesJar()
}

publishAtlantis("atlantis-neoforge", jar = "jar", sources = "sourcesJar", api = adventureLibraries)
offerLoaderJar("jar")

dependencies {
    compileOnly("pixelmon:Pixelmon-${commonMod.mc}-${commonMod.pixelmon}-universal:${commonMod.pixelmon}")

    listOf(
        "com.github.ben-manes.caffeine:caffeine:3.2.4",
        "io.github.classgraph:classgraph:4.8.197",
        "com.zaxxer:HikariCP:4.0.3",
        "com.mysql:mysql-connector-j:${property("mysql_version")}",
        "io.lettuce:lettuce-core:6.2.3.RELEASE",
        "io.projectreactor:reactor-core:3.4.27",
        "org.reactivestreams:reactive-streams:1.0.4",
    ).plus(adventureLibraries).forEach { library ->
        val dependency = implementation(library) {
            exclude(group = "io.netty")
            exclude(group = "org.slf4j")
            exclude(group = "com.google.protobuf")
            exclude(group = "com.google.code.gson")
            exclude(group = "com.google.auto.service")
            exclude(group = "org.jetbrains", module = "annotations")
        }
        jarJar(dependency!!)
        "additionalRuntimeClasspath"(library) {
            exclude(group = "io.netty")
            exclude(group = "org.slf4j")
            exclude(group = "com.google.protobuf")
            exclude(group = "com.google.code.gson")
            exclude(group = "com.google.auto.service")
            exclude(group = "org.jetbrains", module = "annotations")
        }
    }
}

val gametest: SourceSet = sourceSets.create("gametest") {
    val main = sourceSets.main.get()
    compileClasspath += main.compileClasspath + main.output
    runtimeClasspath += main.runtimeClasspath + main.output
}

val pixelmonGametest: SourceSet = sourceSets.create("pixelmonGametest") {
    val main = sourceSets.main.get()
    compileClasspath += main.compileClasspath + main.output + gametest.output
    runtimeClasspath += main.runtimeClasspath + main.output + gametest.output
}

dependencies {
    pixelmonGametest.runtimeOnlyConfigurationName("pixelmon:Pixelmon-${commonMod.mc}-${commonMod.pixelmon}-universal:${commonMod.pixelmon}")
}

val robotPixelmon: Configuration = configurations.create("robotPixelmon") {
    description = "The Pixelmon jar for the mods folders of the robot checks"
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    robotPixelmon("pixelmon:Pixelmon-${commonMod.mc}-${commonMod.pixelmon}-universal:${commonMod.pixelmon}")
}

val cobblemonGametest: SourceSet = sourceSets.create("cobblemonGametest") {
    val main = sourceSets.main.get()
    compileClasspath += main.compileClasspath + main.output + gametest.output
    runtimeClasspath += main.runtimeClasspath + main.output + gametest.output
}

/**
 * Whether this build runs the GameTests of the Cobblemon integration. Only such a build gets the run, with Cobblemon and
 * Kotlin for Forge, which Cobblemon needs on NeoForge.
 */
val runsCobblemonGameTest = gradle.startParameter.taskNames.any { it.substringAfterLast(":") == "runCobblemonGameTestServer" }

if (runsCobblemonGameTest) {
    dependencies {
        listOf("com.cobblemon:neoforge:${commonMod.cobblemon}", "maven.modrinth:kotlin-for-forge:${property("kotlin_for_forge_version")}").forEach {
            cobblemonGametest.runtimeOnlyConfigurationName(it) { isTransitive = false }
        }
    }
}

val locator: SourceSet = sourceSets.create("locator") {
    compileClasspath += sourceSets.main.get().compileClasspath
}

val locatorJar = tasks.register<Jar>("locatorJar") {
    description = "Builds the FML locators that the universal jar holds at its root. They are not part of the NeoForge jar."
    archiveClassifier = "locator"
    from(locator.output)
}

offerJar(LOCATOR_JAR, locatorJar.name)

val locatorTest: SourceSet = sourceSets.create("locatorTest") {
    val main = sourceSets.main.get()
    java.srcDirs(locator.java.srcDirs)
    compileClasspath += locator.compileClasspath + main.output
    runtimeClasspath += main.runtimeClasspath + main.output
}

configurations.named(locatorTest.implementationConfigurationName) { extendsFrom(configurations.testImplementation.get()) }
configurations.named(locatorTest.runtimeOnlyConfigurationName) { extendsFrom(configurations.testRuntimeOnly.get()) }

val locatorTestTask = tasks.register<Test>("locatorTest") {
    description = "Runs the tests of the FML locators. They compile the locator sources again, because a dependency on locatorClasses makes a cycle with the rule in multiloader-common that runs each ProcessResources task after every KSP task."
    group = "verification"
    testClassesDirs = locatorTest.output.classesDirs
    classpath = locatorTest.runtimeClasspath
    useJUnitPlatform()
}

tasks.named("check") {
    dependsOn(locatorTestTask)
}

tasks.named("processResources") {
    mustRunAfter(tasks.matching { it.name == "kspLocatorKotlin" })
}

neoForge {
    accessTransformers.from(rootProject.file("common/src/main/resources/META-INF/accesstransformer.cfg"))
    interfaceInjectionData.from(rootProject.file("common/interfaces.json"))

    runs {
        register("client") {
            client()
            ideName = "NeoForge Client (${project.path})"
        }
        register("server") {
            server()
            ideName = "NeoForge Server (${project.path})"
        }
        register("refusedWorldServer") {
            server()
            gameDirectory = project.file("build/run/refusedWorld")
            disableIdeRun()
        }
        register("refusedRegistryServer") {
            server()
            gameDirectory = project.file("build/run/refusedRegistry")
            disableIdeRun()
        }
        register("gameTestServer") {
            type = "gameTestServer"
            sourceSet = gametest
            gameDirectory = project.file("build/run/gameTest")
            systemProperty("neoforge.enabledGameTestNamespaces", "atlantis_test")
            ideName = "NeoForge GameTest Server (${project.path})"
        }
        if (runsCobblemonGameTest) {
            register("cobblemonGameTestServer") {
                type = "gameTestServer"
                sourceSet = cobblemonGametest
                gameDirectory = project.file("build/run/cobblemonGameTest")
                systemProperty("neoforge.enabledGameTestNamespaces", "atlantis_test")
                systemProperty("atlantis.test.shared", "false")
                ideName = "NeoForge Cobblemon GameTest Server (${project.path})"
            }
        }
        register("pixelmonGameTestServer") {
            type = "gameTestServer"
            sourceSet = pixelmonGametest
            gameDirectory = project.file("build/run/pixelmonGameTest")
            systemProperty("neoforge.enabledGameTestNamespaces", "atlantis_test")
            systemProperty("atlantis.test.shared", "false")
            ideName = "NeoForge Pixelmon GameTest Server (${project.path})"
        }
    }

    parchment {
        commonMod.depOrNull("parchment")?.let {
            mappingsVersion = it
            minecraftVersion = commonMod.mc
        }
    }

    mods {
        register(commonMod.id) {
            sourceSet(sourceSets.main.get())
        }
        register("atlantis_test") {
            sourceSet(gametest)
        }
        register("atlantis_locator") {
            sourceSet(locator)
        }
        register("atlantis_pixelmon_test") {
            sourceSet(pixelmonGametest)
        }
        register("atlantis_cobblemon_test") {
            sourceSet(cobblemonGametest)
        }
    }

    runs.configureEach {
        val integrationTests = mapOf("atlantis_pixelmon_test" to "pixelmonGameTestServer", "atlantis_cobblemon_test" to "cobblemonGameTestServer")
        loadedMods.set(mods.matching { mod -> integrationTests[mod.name].let { it == null || it == name } })
    }
}

sourceSets.main {
    resources.srcDir("src/generated/resources")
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

/**
 * The line that a GameTest server logs after its last test, if it ran at least one required test and none failed.
 * NeoForge ends the process with exit code 0 also when the mods fail to load, so only this line shows that the tests ran.
 */
val TESTS_PASSED = Regex("All [1-9][0-9]* required tests passed")

tasks.withType<JavaExec>().matching { it.name in setOf("runGameTestServer", "runPixelmonGameTestServer", "runCobblemonGameTestServer") }.configureEach {
    jvmArgs(offlineArguments)
    val log = layout.buildDirectory.file("run/${name.removePrefix("run").removeSuffix("Server").replaceFirstChar { it.lowercase() }}/logs/latest.log")
    doFirst { log.get().asFile.delete() }
    doLast {
        val file = log.get().asFile
        if (!file.isFile || file.useLines { lines -> lines.none(TESTS_PASSED::containsMatchIn) }) {
            throw GradleException("The GameTest server ended before its tests passed. See ${file.path}.")
        }
    }
}

tasks.withType<JavaExec>().matching { it.name == "runGameTestServer" }.configureEach {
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

tasks.withType<JavaExec>().matching { it.name == "runPixelmonGameTestServer" }.configureEach {
    group = "verification"
    description = "Runs the GameTests of the Pixelmon integration, with the Pixelmon jar that the build compiles against. Not part of check."
    val runDir = layout.buildDirectory.dir("run/pixelmonGameTest")
    doFirst {
        listOf("config", "world").forEach { runDir.get().asFile.resolve(it).deleteRecursively() }
    }
}

tasks.withType<JavaExec>().matching { it.name == "runCobblemonGameTestServer" }.configureEach {
    group = "verification"
    description = "Runs the GameTests of the Cobblemon integration, with the NeoForge jar of Cobblemon. Not part of check."
    val runDir = layout.buildDirectory.dir("run/cobblemonGameTest")
    doFirst {
        listOf("config", "world").forEach { runDir.get().asFile.resolve(it).deleteRecursively() }
    }
}
