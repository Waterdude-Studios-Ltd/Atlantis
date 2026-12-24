import de.waterdu.atlantis.addon.gradle.lang.registerLangClass

repositories {
    maven("https://libraries.minecraft.net")
    maven("https://plugins.gradle.org/m2/")
    maven("https://maven.neoforged.net/releases/")
    maven("https://repo.spongepowered.org/repository/maven-public/")
    maven("https://maven.impactdev.net/repository/development/")
    maven("https://jitpack.io")
    maven("https://waterdu.de/maven") { content { includeGroupAndSubgroups("de.waterdu") } }
    maven("https://hub.spigotmc.org/nexus/repository/public/")
    mavenCentral()
    mavenLocal()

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

plugins {
    id("multiloader-common")
    id("fabric-loom")
    kotlin("jvm")
    id("com.google.devtools.ksp") version "2.3.12"
    id("dev.kikugie.fletching-table.fabric") version "0.1.0-alpha.14"
    id("java-library")
    id("maven-publish")
}

stonecutter {

}

fletchingTable {
    j52j.register("main") {
        extension("json", "**/*.json5")
    }
}

loom {
    mixin {
        useLegacyMixinAp = false
    }
    interfaceInjection {
        enableDependencyInterfaceInjection = true
    }
    accessWidenerPath = rootProject.file("common/src/main/resources/atlantis.accesswidener")
}

dependencies {
    val is_atlantis = commonMod.id == "atlantis"

    fun localOptionalJar(name: String): File? = listOfNotNull(
        rootProject.file("libs/$name"),
        file("${System.getProperty("user.home")}/Code/Libraries/$name"),
        System.getenv("LIBRARIES_DIR")?.let { file("$it/$name") }
    ).firstOrNull { it.isFile }

    fun optionalIntegration(
        version: String,
        dependencies: (String) -> List<String>,
        localJar: String,
        transitive: Boolean = true
    ) {
        version.takeIf { it.isNotBlank() }?.let { dependencies(it).forEach { dependency -> compileOnly(dependency) { isTransitive = transitive } } }
            ?: localOptionalJar(localJar)?.let { compileOnly(files(it)) }
    }

    minecraft("com.mojang:minecraft:${commonMod.mc}")
    mappings(loom.layered {
        officialMojangMappings()
        commonMod.depOrNull("parchment")?.let { parchmentVersion ->
            parchment("org.parchmentmc.data:parchment-${commonMod.mc}:$parchmentVersion@zip")
        }
    })

    compileOnly("org.spongepowered:mixin:0.8.5")
    compileOnly("io.github.llamalad7:mixinextras-common:0.4.1")

    implementation("org.jspecify:jspecify:1.0.0")
    annotationProcessor("org.jspecify:jspecify:1.0.0")

    implementation(fileTree("libs") {
        include("*.jar")
    })

    if (is_atlantis) {
        compileOnly("io.netty:netty-all:4.1.86.Final")
        compileOnly("com.zaxxer:HikariCP:4.0.3")
        compileOnly("com.mysql:mysql-connector-j:${property("mysql_version")}")
        compileOnly("io.lettuce:lettuce-core:6.2.3.RELEASE")
        compileOnly("com.github.ben-manes.caffeine:caffeine:3.2.4")
        compileOnly("com.electronwill.night-config:core:3.8.3")
        compileOnly("com.electronwill.night-config:toml:3.8.3")
        compileOnly("io.github.classgraph:classgraph:4.8.197")
        compileOnly("org.apache.maven:maven-artifact:3.8.5")
        compileOnly("org.ow2.asm:asm-tree:9.6")
        compileOnly("org.ow2.asm:asm-analysis:9.6")

        compileOnly("org.spigotmc:spigot-api:${commonMod.mc}-R0.1-SNAPSHOT")

        adventureLibraries.forEach {
            compileOnly(it)
            testImplementation(it)
        }

        listOf(
            "com.zaxxer:HikariCP:4.0.3",
            "com.mysql:mysql-connector-j:${property("mysql_version")}",
            "io.lettuce:lettuce-core:6.2.3.RELEASE",
            "com.github.ben-manes.caffeine:caffeine:3.2.4",
            "com.electronwill.night-config:core:3.8.3",
            "com.electronwill.night-config:toml:3.8.3",
            "io.github.classgraph:classgraph:4.8.197",
            "org.apache.maven:maven-artifact:3.8.5",
        ).forEach { testImplementation(it) }

        testImplementation("org.spigotmc:spigot-api:${commonMod.mc}-R0.1-SNAPSHOT") { isTransitive = false }
        testImplementation("org.spongepowered:mixin:0.8.5")
        testImplementation("org.ow2.asm:asm-tree:9.6")
        testImplementation("org.ow2.asm:asm-analysis:9.6")
        testImplementation("io.github.llamalad7:mixinextras-common:0.4.1")
        testImplementation("com.google.testing.compile:compile-testing:0.21.0")
        testImplementation(platform("org.testcontainers:testcontainers-bom:1.21.4"))
        testImplementation("org.testcontainers:junit-jupiter")
        testImplementation("org.testcontainers:mysql")
    } else {
        implementation("de.waterdu.atlantis:Atlantis121:0.0.1")
    }

    optionalIntegration(
        commonMod.cobblemon,
        { version -> listOf("com.cobblemon:neoforge:$version") },
        "Cobblemon.jar",
        transitive = false
    )
    optionalIntegration(
        commonMod.impactor,
        { version -> listOf("economy", "core").map { "net.impactdev.impactor.api:$it:$version" } },
        "Impactor.jar",
        transitive = false
    )
    if (commonMod.impactor.isNotBlank()) {
        listOf("economy", "core").forEach { testImplementation("net.impactdev.impactor.api:$it:${commonMod.impactor}") { isTransitive = false } }
    } else {
        localOptionalJar("Impactor.jar")?.let { testImplementation(files(it)) }
    }
    optionalIntegration(
        commonMod.fpapi,
        { version -> listOf("com.envyful.papi:api:$version") },
        "FPAPI121.jar"
    )
}

sourceSets.test {
    java.srcDir(rootProject.file("addon-gradle/src/syncedExamples/java"))
    kotlin.srcDir(rootProject.file("addon-gradle/src/syncedExamples/kotlin"))
}

java {
    withSourcesJar()
}

val agentTestJar = tasks.register<Jar>("agentTestJar") {
    description = "Builds a jar with only the Atlantis agent, for the agent tests."
    archiveBaseName.set("atlantis-agent-test")
    destinationDirectory.set(layout.buildDirectory.dir("agent-test"))
    from(sourceSets["main"].output) {
        include("de/waterdu/atlantis/agent/**")
    }
    manifest {
        attributes(
            "Premain-Class" to "de.waterdu.atlantis.agent.AtlantisAgent",
            "Agent-Class" to "de.waterdu.atlantis.agent.AtlantisAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true"
        )
    }
}

val pixelmonJar: Configuration by configurations.creating {
    description = "The Pixelmon jar whose item IDs PokemonItemsJarTest checks"
    isCanBeConsumed = false
    isTransitive = false
}

val cobblemonJar: Configuration by configurations.creating {
    description = "The Cobblemon jar whose item IDs PokemonItemsJarTest checks, and its code CobblemonMixinPluginTest"
    isCanBeConsumed = false
    isTransitive = false
}

val cobblemonFabricJar: Configuration by configurations.creating {
    description = "The Fabric jar of Cobblemon, with intermediary names, whose code CobblemonMixinPluginTest checks"
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    commonMod.pixelmon.takeIf { it.isNotBlank() }?.let { pixelmonJar("pixelmon:Pixelmon-${commonMod.mc}-$it-universal:$it") }
    commonMod.cobblemon.takeIf { it.isNotBlank() }?.let { cobblemonJar("com.cobblemon:neoforge:$it") }
    commonMod.cobblemon.takeIf { it.isNotBlank() }?.let { cobblemonFabricJar("com.cobblemon:fabric:$it") }
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("integration", "agent", "cobblemon")
    }
    val pokemonModJars = mapOf(
        "atlantis.test.pixelmonJar" to pixelmonJar.incoming.artifactView { lenient(true) }.files,
        "atlantis.test.cobblemonJar" to cobblemonJar.incoming.artifactView { lenient(true) }.files
    )
    pokemonModJars.forEach { (property, files) -> inputs.files(files).withPropertyName(property).optional() }
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        pokemonModJars.mapNotNull { (property, files) -> files.files.firstOrNull()?.let { "-D$property=${it.absolutePath}" } }
    })
}

tasks.register<Test>("cobblemonCodeTest") {
    description = "Checks the code of the Fabric jar of Cobblemon, which is a large download. runCobblemonGameTest runs it first."
    group = "verification"
    val test = tasks.named<Test>("test").get()
    testClassesDirs = test.testClassesDirs
    classpath = test.classpath
    inputs.files(cobblemonFabricJar).withPropertyName("cobblemonFabricJar")
    val jar = cobblemonFabricJar.elements
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        val file = jar.get().singleOrNull() ?: throw GradleException("cobblemonCodeTest needs one Cobblemon jar for Fabric. Set cobblemon_version in gradle.properties.")
        listOf("-Datlantis.test.cobblemonFabricJar=" + file.asFile.absolutePath)
    })
    useJUnitPlatform {
        includeTags("cobblemon")
    }
}

tasks.register<Test>("agentTest") {
    description = "Runs tests tagged 'agent' with the Atlantis agent loaded, to compare AddonDiff with real class redefinition."
    group = "verification"
    val test = tasks.named<Test>("test").get()
    testClassesDirs = test.testClassesDirs
    classpath = test.classpath
    dependsOn(agentTestJar)
    val agent = agentTestJar.flatMap { it.archiveFile }
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-javaagent:" + agent.get().asFile.absolutePath) })
    useJUnitPlatform {
        includeTags("agent")
    }
}

val generateBuildInfo = tasks.register("generateBuildInfo") {
    description = "Generates `BuildInfo` which provides constants to the built mod"
    val id = commonMod.id
    val name = commonMod.name
    val version = commonMod.version
    val output = layout.buildDirectory.dir("generated/sources/buildInfo/java")
    inputs.property("id", id)
    inputs.property("name", name)
    inputs.property("version", version)
    outputs.dir(output)
    doLast {
        val file = output.get().file("de/waterdu/atlantis/BuildInfo.java").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            package de.waterdu.atlantis;

            final class BuildInfo {
                static final String ID = "$id";
                static final String NAME = "$name";
                static final String VERSION = "$version";
            }
            """.trimIndent() + "\n"
        )
    }
}

sourceSets.main {
    java.srcDir(generateBuildInfo)
}

val generateLangClass = registerLangClass(provider { "atlantis" }, provider { "de.waterdu.atlantis" }, provider { "Strings" })

publishAtlantis("atlantis-common", sources = "remapSourcesJar", api = adventureLibraries)

val gametest: SourceSet = sourceSets.create("gametest") {
    val main = sourceSets.main.get()
    compileClasspath += main.compileClasspath + main.output
    runtimeClasspath += main.runtimeClasspath + main.output
}

val cobblemonGametest: SourceSet = sourceSets.create("cobblemonGametest") {
    val main = sourceSets.main.get()
    compileClasspath += main.compileClasspath + main.output + gametest.output
    runtimeClasspath += main.runtimeClasspath + main.output + gametest.output
}

val addonFixtureSources = rootProject.file("common/src/gametest/fixtures")
val addonFixtureResources = layout.buildDirectory.dir("generated/addonFixtures")

fun compileAddonFixture(variant: String, vararg baseVariants: String) = tasks.register<JavaCompile>("compileAddonFixture${variant.replaceFirstChar { it.uppercase() }}") {
    description = "Compiles the $variant variant of the Trident GameTest fixture addon"
    source(addonFixtureSources.resolve("$variant/java"))
    baseVariants.forEach { source(addonFixtureSources.resolve("$it/java")) }

    classpath = sourceSets.main.get().compileClasspath + sourceSets.main.get().output
    destinationDirectory = layout.buildDirectory.dir("addonFixtures/classes/$variant")
    options.release = 21
    options.annotationProcessorPath = files()
    options.compilerArgs.add("-proc:none")
}

val addonFixtureBases = mapOf(
    "v1" to listOf(),
    "v2" to listOf(),
    "schema" to listOf(),
    "lang" to listOf("v1"),
    "clientapi" to listOf("v1"),
    "mixins1" to listOf("mixins"),
    "mixins2" to listOf("mixins"),
    "mixins3" to listOf("mixins", "mixins2"),
    "mixinsfail" to listOf("mixins"),
    "mixinsbroken" to listOf(),
    "mixinsfixed" to listOf(),
    "mixinsloop" to listOf("mixinsfixed"),
    "leftoutfixed" to listOf("leftout")
)

val addonFixtureJars = addonFixtureBases.map { (variant, bases) ->
    val taskSuffix = variant.replaceFirstChar { it.uppercase() }
    val compileFixture = compileAddonFixture(variant, *bases.toTypedArray())
    tasks.register<Jar>("addonFixtureJar$taskSuffix") {
        description = "Packs the $variant variant of the Trident GameTest fixture addon"
        from(compileFixture.flatMap { it.destinationDirectory })
        from(addonFixtureSources.resolve("$variant/resources"))
        archiveFileName = "trident-fixture-$variant.jar"
        destinationDirectory = addonFixtureResources.map { it.dir("trident-fixtures") }
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

val compileAddonFixtureEarly = compileAddonFixture("early")
val compileAddonFixtureRefused = compileAddonFixture("refused")
val compileAddonFixtureJoincheck = compileAddonFixture("joincheck")
val compileAddonFixtureRobot = compileAddonFixture("robot")
val compileAddonFixtureRobotPixelmon = compileAddonFixture("robotpixelmon")
val compileAddonFixtureClient = compileAddonFixture("client")
val compileAddonFixtureFailedRegistry = compileAddonFixture("failedregistry")
val compileAddonFixtureLeftout = compileAddonFixture("leftout")
val compileAddonFixtureFailed = listOf("failed", "failedlibrary", "failedmiddle", "faileddependent").associateWith { compileAddonFixture(it) }

listOf("failedmiddle" to "failedlibrary", "faileddependent" to "failedlibrary", "faileddependent" to "failedmiddle").forEach { (addon, dependency) ->
    val dependencyClasses = compileAddonFixtureFailed.getValue(dependency).flatMap { it.destinationDirectory }
    compileAddonFixtureFailed.getValue(addon).configure { classpath += files(dependencyClasses) }
}

tasks.named("check") {
    dependsOn(compileAddonFixtureRobot)
}

compileAddonFixtureRobotPixelmon.configure { classpath += files(compileAddonFixtureRobot.flatMap { it.destinationDirectory }) + pixelmonJar }

val addonFixtureJarsRobot = mapOf("robot" to compileAddonFixtureRobot, "robotpixelmon" to compileAddonFixtureRobotPixelmon).mapValues { (variant, compileFixture) ->
    tasks.register<Jar>("addonFixtureJar${variant.replaceFirstChar { it.uppercase() }}") {
        description = "Packs the $variant addon of the robot checks"
        from(compileFixture.flatMap { it.destinationDirectory })
        from(addonFixtureSources.resolve("$variant/resources"))
        archiveFileName = "$variant.jar"
        destinationDirectory = layout.buildDirectory.dir("addonFixtures/robot")
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

val addonFixtureJarRefused = tasks.register<Jar>("addonFixtureJarRefused") {
    description = "Packs the Trident GameTest fixture addon that Trident refuses"
    from(compileAddonFixtureRefused.flatMap { it.destinationDirectory })
    from(addonFixtureSources.resolve("refused/resources"))
    archiveFileName = "trident-fixture-refused.jar"
    destinationDirectory = layout.buildDirectory.dir("addonFixtures/jars")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val addonFixtureJarClient = tasks.register<Jar>("addonFixtureJarClient") {
    description = "Packs the Trident GameTest fixture addon with a client part"
    from(compileAddonFixtureClient.flatMap { it.destinationDirectory })
    from(addonFixtureSources.resolve("client/resources"))
    archiveFileName = "trident-fixture-client.jar"
    destinationDirectory = layout.buildDirectory.dir("addonFixtures/jars")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val addonFixtureJarFailedRegistry = tasks.register<Jar>("addonFixtureJarFailedRegistry") {
    description = "Packs the fixture addon whose listener of registry injection fails"
    from(compileAddonFixtureFailedRegistry.flatMap { it.destinationDirectory })
    from(addonFixtureSources.resolve("failedregistry/resources"))
    archiveFileName = "trident-fixture-failedregistry.jar"
    destinationDirectory = layout.buildDirectory.dir("addonFixtures/jars")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val addonFixtureJarLeftout = tasks.register<Jar>("addonFixtureJarLeftout") {
    description = "Packs the Trident GameTest fixture addon with mixin configs that Mixin cannot create"
    from(compileAddonFixtureLeftout.flatMap { it.destinationDirectory })
    from(addonFixtureSources.resolve("leftout/resources"))
    archiveFileName = "trident-fixture-leftout.jar"
    destinationDirectory = layout.buildDirectory.dir("addonFixtures/jars")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val addonFixtureJarsFailed = compileAddonFixtureFailed.map { (variant, compileFixture) ->
    tasks.register<Jar>("addonFixtureJar${variant.replaceFirstChar { it.uppercase() }}") {
        description = "Packs the $variant fixture addon, for the GameTests of an addon whose setup fails at the start"
        from(compileFixture.flatMap { it.destinationDirectory })
        from(addonFixtureSources.resolve("$variant/resources"))
        archiveFileName = "trident-fixture-$variant.jar"
        destinationDirectory = layout.buildDirectory.dir("addonFixtures/jars")
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
}

val addonEarlyFixture: Configuration = configurations.create("addonEarlyFixture") {
    description = "The class and resource folders of the early fixture addon, which the GameTest runs load as the dev addon"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonRefusedFixture: Configuration = configurations.create("addonRefusedFixture") {
    description = "The jar of the refused fixture addon, which the GameTest runs put in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonClientFixture: Configuration = configurations.create("addonClientFixture") {
    description = "The jar of the fixture addon with a client part, which the GameTest runs put in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonLeftoutFixture: Configuration = configurations.create("addonLeftoutFixture") {
    description = "The jar of the fixture addon with mixin configs that Mixin cannot create, which the GameTest runs put in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonFailedFixture: Configuration = configurations.create("addonFailedFixture") {
    description = "The jars of the fixture addons whose setup fails, and of their dependents, which the GameTest runs put in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonFailedRegistryFixture: Configuration = configurations.create("addonFailedRegistryFixture") {
    description = "The jar of the fixture addon whose listener of registry injection fails, which runRefusedRegistryServer puts in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonJoinCheckFixture: Configuration = configurations.create("addonJoinCheckFixture") {
    description = "The class and resource folders of the join check addon, which the join checks load as the dev addon"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonRobotFixture: Configuration = configurations.create("addonRobotFixture") {
    description = "The jar of the robot addon, which the robot checks put in config/atlantis/trident"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val addonRobotPixelmonFixture: Configuration = configurations.create("addonRobotPixelmonFixture") {
    description = "The jar of the addon that lets the robot read the screens of Pixelmon"
    isCanBeResolved = false
    isCanBeConsumed = true
}

val commonJava: Configuration by configurations.creating {
    isCanBeResolved = false
    isCanBeConsumed = true
}

val commonResources: Configuration by configurations.creating {
    isCanBeResolved = false
    isCanBeConsumed = true
}

val commonGametestJava: Configuration = configurations.create("commonGametestJava") {
    isCanBeResolved = false
    isCanBeConsumed = true
}

val commonGametestResources: Configuration = configurations.create("commonGametestResources") {
    isCanBeResolved = false
    isCanBeConsumed = true
}

val commonCobblemonGametestJava: Configuration = configurations.create("commonCobblemonGametestJava") {
    isCanBeResolved = false
    isCanBeConsumed = true
}

artifacts {
    afterEvaluate {
        val mainSourceSet = sourceSets.main.get()
        mainSourceSet.java.sourceDirectories.files.forEach {
            add(commonJava.name, it) { builtBy(generateBuildInfo, generateLangClass) }
        }
        mainSourceSet.resources.sourceDirectories.files.forEach {
            add(commonResources.name, it)
        }
        gametest.java.sourceDirectories.files.forEach {
            add(commonGametestJava.name, it)
        }
        cobblemonGametest.java.sourceDirectories.files.forEach {
            add(commonCobblemonGametestJava.name, it)
        }
        gametest.resources.sourceDirectories.files.forEach {
            add(commonGametestResources.name, it)
        }
        add(commonGametestResources.name, addonFixtureResources) { builtBy(addonFixtureJars) }
        add(addonEarlyFixture.name, compileAddonFixtureEarly.flatMap { it.destinationDirectory }) { builtBy(compileAddonFixtureEarly) }
        add(addonEarlyFixture.name, addonFixtureSources.resolve("early/resources"))
        add(addonRefusedFixture.name, addonFixtureJarRefused)
        add(addonClientFixture.name, addonFixtureJarClient)
        add(addonFailedRegistryFixture.name, addonFixtureJarFailedRegistry)
        add(addonLeftoutFixture.name, addonFixtureJarLeftout)
        addonFixtureJarsFailed.forEach { add(addonFailedFixture.name, it) }
        add(addonJoinCheckFixture.name, compileAddonFixtureJoincheck.flatMap { it.destinationDirectory }) { builtBy(compileAddonFixtureJoincheck) }
        add(addonJoinCheckFixture.name, addonFixtureSources.resolve("joincheck/resources"))
        add(addonRobotFixture.name, addonFixtureJarsRobot.getValue("robot"))
        add(addonRobotPixelmonFixture.name, addonFixtureJarsRobot.getValue("robotpixelmon"))
    }
}
