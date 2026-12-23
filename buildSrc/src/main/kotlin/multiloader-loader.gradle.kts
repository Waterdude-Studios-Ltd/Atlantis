plugins {
    id("java")
    id("idea")
    id("multiloader-common")
}

val commonJava: Configuration by configurations.creating {
    isCanBeResolved = true
}
val commonResources: Configuration by configurations.creating {
    isCanBeResolved = true
}

val commonGametestJava: Configuration = configurations.create("commonGametestJava") {
    isCanBeResolved = true
}
val commonGametestResources: Configuration = configurations.create("commonGametestResources") {
    isCanBeResolved = true
}
val commonCobblemonGametestJava: Configuration = configurations.create("commonCobblemonGametestJava") {
    isCanBeResolved = true
}

val addonEarlyFixture: Configuration = configurations.create("addonEarlyFixture") {
    isCanBeResolved = true
}
val addonRefusedFixture: Configuration = configurations.create("addonRefusedFixture") {
    isCanBeResolved = true
}
val addonClientFixture: Configuration = configurations.create("addonClientFixture") {
    isCanBeResolved = true
}
val addonLeftoutFixture: Configuration = configurations.create("addonLeftoutFixture") {
    isCanBeResolved = true
}
val addonFailedFixture: Configuration = configurations.create("addonFailedFixture") {
    isCanBeResolved = true
}
val addonFailedRegistryFixture: Configuration = configurations.create("addonFailedRegistryFixture") {
    isCanBeResolved = true
}
val addonJoinCheckFixture: Configuration = configurations.create("addonJoinCheckFixture") {
    isCanBeResolved = true
}

val is_atlantis = commonMod.id == "atlantis"

fun localOptionalJar(name: String): File? = listOfNotNull(
    rootProject.file("libs/$name"),
    file("${System.getProperty("user.home")}/Code/Libraries/$name"),
    System.getenv("LIBRARIES_DIR")?.let { file("$it/$name") }
).firstOrNull { it.isFile }

fun DependencyHandlerScope.optionalIntegration(
    version: String,
    dependencies: (String) -> List<String>,
    localJar: String,
    transitive: Boolean = true
) {
    version.takeIf { it.isNotBlank() }?.let { dependencies(it).forEach { dependency -> "compileOnly"(dependency) { isTransitive = transitive } } }
        ?: localOptionalJar(localJar)?.let { "compileOnly"(files(it)) }
}

dependencies {
    val commonPath = common.hierarchy.toString()
    compileOnly(project(path = commonPath))
    commonJava(project(path = commonPath, configuration = "commonJava"))
    commonResources(project(path = commonPath, configuration = "commonResources"))
    commonGametestJava(project(path = commonPath, configuration = "commonGametestJava"))
    commonGametestResources(project(path = commonPath, configuration = "commonGametestResources"))
    commonCobblemonGametestJava(project(path = commonPath, configuration = "commonCobblemonGametestJava"))
    addonEarlyFixture(project(path = commonPath, configuration = "addonEarlyFixture"))
    addonRefusedFixture(project(path = commonPath, configuration = "addonRefusedFixture"))
    addonClientFixture(project(path = commonPath, configuration = "addonClientFixture"))
    addonLeftoutFixture(project(path = commonPath, configuration = "addonLeftoutFixture"))
    addonFailedFixture(project(path = commonPath, configuration = "addonFailedFixture"))
    addonFailedRegistryFixture(project(path = commonPath, configuration = "addonFailedRegistryFixture"))
    addonJoinCheckFixture(project(path = commonPath, configuration = "addonJoinCheckFixture"))

    "compileOnly"("org.jspecify:jspecify:1.0.0")
    "annotationProcessor"("org.jspecify:jspecify:1.0.0")
    "compileOnly"("io.github.llamalad7:mixinextras-common:0.4.1")

    if (is_atlantis) {
        "compileOnly"("io.netty:netty-all:4.1.86.Final")
        "compileOnly"("com.zaxxer:HikariCP:4.0.3")
        "compileOnly"("mysql:mysql-connector-java:8.0.29")
        "compileOnly"("io.lettuce:lettuce-core:6.2.3.RELEASE")
        "compileOnly"("com.github.ben-manes.caffeine:caffeine:3.2.4")
        "compileOnly"("io.github.classgraph:classgraph:4.8.197")
        "compileOnly"("org.spigotmc:spigot-api:${commonMod.mc}-R0.1-SNAPSHOT")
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
    optionalIntegration(
        commonMod.fpapi,
        { version -> listOf("com.envyful.papi:api:$version") },
        "FPAPI121.jar"
    )
}

tasks {
    compileJava {
        dependsOn(commonJava)
        source(commonJava)
    }

    matching { it.name == "sourcesJar" }.withType<Jar>().configureEach {
        dependsOn(commonJava)
        from(commonJava)
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }

    processResources {
        dependsOn(commonResources)
        from(commonResources) {
            exclude("fabric.mod.json")
        }
    }
}

if (is_atlantis) {
    val processResources = tasks.named<ProcessResources>("processResources")
    val checkClientIsolation = tasks.register<CheckClientIsolation>("checkClientIsolation") {
        group = "verification"
        description = "Checks that only the client package and the client mixins name de.waterdu.atlantis.client, which a dedicated server never loads."
        dependsOn(processResources)
        classes.from(sourceSets.main.get().output.classesDirs)
        mixinConfigs.from(processResources.map { fileTree(it.destinationDir) { include("*.mixins.json") } })
        marker.set(layout.buildDirectory.file("client-isolation/checked.txt"))
    }
    tasks.named("check") {
        dependsOn(checkClientIsolation)
    }

    tasks.withType<Jar>().matching { it.name == "jar" || it.name == "remapJar" }.configureEach {
        manifest {
            attributes(
                "Premain-Class" to "de.waterdu.atlantis.agent.AtlantisAgent",
                "Agent-Class" to "de.waterdu.atlantis.agent.AtlantisAgent",
                "Can-Redefine-Classes" to "true",
                "Can-Retransform-Classes" to "true"
            )
        }
    }

    tasks.register<Jar>("agentJar") {
        group = "build"
        description = "Builds a jar with only the Atlantis agent, for -javaagent in dev runs where the mod jar would load twice."
        archiveBaseName.set("atlantis-agent")
        archiveVersion.set(project.version.toString())
        destinationDirectory.set(layout.buildDirectory.dir("agent"))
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

    val gameTestAgent = providers.gradleProperty("gameTestAgent").map {
        when (it) {
            "", "true", "enhanced" -> "enhanced"
            "stock" -> "stock"
            "false", "none" -> "none"
            else -> throw GradleException("-PgameTestAgent=$it is not known. Use enhanced (the default), stock or none.")
        }
    }.getOrElse("none")
    val agentJar = tasks.named<Jar>("agentJar")
    tasks.withType<JavaExec>().matching { it.name == "runGameTest" || it.name == "runGameTestServer" }.configureEach {
        val agent = agentJar.flatMap { it.archiveFile }
        if (gameTestAgent != "none") {
            dependsOn(agentJar)
        }

        jvmArgumentProviders.add(CommandLineArgumentProvider {
            buildList {
                add("-Datlantis.test.agent=$gameTestAgent")
                if (gameTestAgent != "none") {
                    add("-javaagent:" + agent.get().asFile.absolutePath)
                }
                if (gameTestAgent == "enhanced") {
                    addAll(listOf("-XX:+IgnoreUnrecognizedVMOptions", "-XX:+AllowEnhancedClassRedefinition"))
                }
            }
        })
    }
}

sourceSets.matching { it.name == "gametest" }.configureEach {
    tasks.named<JavaCompile>(compileJavaTaskName) {
        dependsOn(commonGametestJava)
        source(commonGametestJava)
    }
    tasks.named<ProcessResources>(processResourcesTaskName) {
        dependsOn(commonGametestResources)
        from(commonGametestResources)
    }
}

sourceSets.matching { it.name == "cobblemonGametest" }.configureEach {
    tasks.named<JavaCompile>(compileJavaTaskName) {
        dependsOn(commonCobblemonGametestJava)
        source(commonCobblemonGametestJava)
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
