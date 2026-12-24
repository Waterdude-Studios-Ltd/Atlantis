import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.RestoreUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.RunFiles
import de.waterdu.atlantis.addon.gradle.remote.SftpTask
import de.waterdu.atlantis.addon.gradle.remote.UpdateJson
import joincheck.JoinCheck
import joincheck.JoinCheckPrepare
import joincheck.Side
import joincheck.VanillaFiles
import robot.Integration
import robot.RobotCheck

plugins {
    id("dev.kikugie.stonecutter")
    `maven-publish`
}

stonecutter active "1.21.1"
val publishMinecraft = providers.gradleProperty("publish.minecraft").getOrElse("1.21.1")

val cleanMavenStaging = tasks.register<Delete>("cleanMavenStaging") {
    delete(layout.buildDirectory.dir(MAVEN_STAGING))
}

val stageAddonGradle = tasks.register<GradleBuild>("stageAddonGradle") {
    dir = file("addon-gradle")
    tasks = listOf("publishAllPublicationsToStagingRepository")
    mustRunAfter(cleanMavenStaging)
}

fun flag(name: String) = providers.gradleProperty(name).map { it != "false" }.orElse(false)

fun SftpTask.connection() {
    fun setting(key: String) = providers.gradleProperty("waterdude.sftp.$key")
    host = setting("host")
    port = setting("port").orElse("22").map(String::toInt)
    user = setting("user")
    password = setting("password")
    dryRun = flag("dryRun")
}

val mavenIndex = layout.buildDirectory.file("maven-index/index.html")

val modVersion = providers.gradleProperty("mod.version")

/**
 * The changelog of [modVersion]: `-Pchangelog`, or else the trimmed content of `changelogs/<version>.md`. The provider
 * fails when it is read without either, so that no release is published without a changelog.
 */
val modChangelog = providers.gradleProperty("changelog").orElse(
    providers.fileContents(modVersion.map { layout.projectDirectory.file("changelogs/$it.md") }).asText.map(String::trim)
).orElse(modVersion.map<String> { version ->
    throw GradleException("changelogs/$version.md does not exist. Write the changelog of $version there, or pass -Pchangelog=...")
})

val generateUpdateJson = tasks.register<GenerateUpdateJson>("generateUpdateJson") {
    group = "publishing"
    description = "Merges this version into Atlantis' update JSON and writes it to build/updates."
    url = providers.gradleProperty("mod.updatesUrl")
    modId = providers.gradleProperty("mod.id")
    version = modVersion
    homepage = providers.gradleProperty("mod.homepage")
    changelog = modChangelog
    recommended = providers.gradleProperty("recommended").map { it != "false" }.orElse(modVersion.map(UpdateJson::isRecommendedByDefault))
    minecraft = listOf(publishMinecraft)
    force = flag("force")
    newFile = flag("newUpdateJson")
    outputDirectory = layout.buildDirectory.dir("updates")
}

val universalFabric: Configuration = configurations.create("universalFabric") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val universalNeoForge: Configuration = configurations.create("universalNeoForge") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
val universalLocator: Configuration = configurations.create("universalLocator") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    universalFabric(project(path = ":fabric:$publishMinecraft", configuration = LOADER_JAR))
    universalNeoForge(project(path = ":neoforge:$publishMinecraft", configuration = LOADER_JAR))
    universalLocator(project(path = ":neoforge:$publishMinecraft", configuration = LOCATOR_JAR))
}

fun modProperty(key: String) = providers.gradleProperty("mod.$key")

val universalJar = tasks.register<UniversalJar>("universalJar") {
    group = "build"
    description = "Builds build/libs/atlantis-<version>+<mc>.jar, which holds the Fabric and NeoForge jars and runs on both loaders."
    dependsOn(universalFabric, universalNeoForge, universalLocator)
    fabricJar.fileProvider(universalFabric.elements.map { it.single().asFile })
    neoForgeJar.fileProvider(universalNeoForge.elements.map { it.single().asFile })
    locatorJar.fileProvider(universalLocator.elements.map { it.single().asFile })
    modId = modProperty("id")
    modName = modProperty("name")
    modVersion = modProperty("version")
    minecraft = publishMinecraft
    mavenGroup = modProperty("group").map { "$it.atlantis" }
    archiveFile = layout.buildDirectory.file(modProperty("id").zip(modProperty("version")) { id, version -> "libs/$id-$version+$publishMinecraft.jar" })
}

publishing {
    publications.create<MavenPublication>("universal") {
        groupId = modProperty("group").get() + ".atlantis"
        artifactId = modProperty("id").get()
        version = modVersion.get() + "+" + publishMinecraft
        artifact(universalJar.flatMap { it.archiveFile }) {
            builtBy(universalJar)
            extension = "jar"
        }
        pom {
            name = modProperty("name")
            description = modProperty("description")
            url = modProperty("homepage")
            licenses {
                modProperty("license").get().split(",").map { it.trim() }.forEach { license ->
                    license { name = license }
                }
            }
            developers {
                developer { name = modProperty("author") }
            }
            scm {
                url = modProperty("github")
            }
        }
    }
    repositories {
        maven(layout.buildDirectory.dir(MAVEN_STAGING)) { name = "Staging" }
    }
}

tasks.matching { it.name.endsWith("ToStagingRepository") }.configureEach {
    mustRunAfter(cleanMavenStaging)
}

val restoreUpdateJson = tasks.register<RestoreUpdateJson>("restoreUpdateJson") {
    group = "publishing"
    description = "Restores Atlantis' update JSON on the server if its upload was interrupted. Each upload runs it first. It changes the real server, unless -PdryRun is passed."
    connection()
    remotePath = providers.gradleProperty("waterdude.sftp.updatesPath")
}

registerPublishTasks(
    generate = generateUpdateJson,
    restore = restoreUpdateJson,
    uploadStaging = {
        dependsOn(cleanMavenStaging, stageAddonGradle, "publishUniversalPublicationToStagingRepository")
        listOf("common", "fabric", "neoforge").forEach { dependsOn(":$it:$publishMinecraft:publishAllPublicationsToStagingRepository") }

        connection()
        staging = layout.buildDirectory.dir(MAVEN_STAGING)
        schema = layout.projectDirectory.file("common/src/main/resources/schemas/addon.schema.json")
        version = modVersion
        mavenPath = providers.gradleProperty("waterdude.sftp.mavenPath")
        schemaPath = providers.gradleProperty("waterdude.sftp.schemaPath")
        repositoryUrl = providers.gradleProperty("waterdude.maven.url")
        indexOutput = mavenIndex
        force = flag("force")
    },
    uploadUpdates = {
        connection()
        updates = generateUpdateJson.flatMap { it.outputDirectory }
        remotePath = providers.gradleProperty("waterdude.sftp.updatesPath")
        force = flag("force")
    }
)

tasks.register<UpdateMavenIndex>("updateMavenIndex") {
    group = "publishing"
    description = "Regenerates the index page of the Waterdude maven from the artifacts on the server. It uploads the page for real, unless -PdryRun is passed."

    connection()
    mavenPath = providers.gradleProperty("waterdude.sftp.mavenPath")
    repositoryUrl = providers.gradleProperty("waterdude.maven.url")
    output = mavenIndex
}

tasks.register<UpdateRunChecksums>("updateRunChecksums") {
    group = "build setup"
    description = "Downloads the files that the addon runs and the Arclight runs need, and writes their SHA-256 into gradle.properties. Run it after a change of one of their versions."

    val version = { name: String -> providers.gradleProperty(name).get() }
    val arclight = { loader: String -> RunFiles.arclight(version("arclight_release"), version("arclight_build"), loader, publishMinecraft) }
    val files = mapOf(
        "arclight_neoforge_sha256" to arclight("neoforge"),
        "arclight_fabric_sha256" to arclight("fabric"),
        "vault_plugin_sha256" to RunFiles.vault(version("vault_plugin_version")),
        "essentialsx_sha256" to RunFiles.essentialsx(version("essentialsx_version")),
        "pixelmon_sha256" to RunFiles.pixelmon(version("pixelmon_version"), publishMinecraft)
    )
    urls = files.mapValues { it.value.url }
    fileNames = files.mapValues { it.value.fileName }
    cache = gradle.gradleUserHomeDir.resolve(RunFiles.CACHE)
    propertiesFile = layout.projectDirectory.file("gradle.properties")
}

tasks.register<JoinCheck>("joinCheck") {
    group = "verification"
    description = "Runs the headless join checks: real clients join real servers, and each cell reports PASS or FAIL. Run it through scripts/headless."
    cells = providers.gradleProperty("cells").orElse("")
    timeoutSeconds = providers.gradleProperty("joincheck.timeout").map { value ->
        value.toLongOrNull()?.takeIf { it > 0 } ?: throw GradleException("joincheck.timeout must be a whole number of seconds above 0, not '$value'")
    }.orElse(JoinCheck.DEFAULT_TIMEOUT_SECONDS)
    outputDirectory = layout.buildDirectory.dir("join-checks")
    fixture.from(project(":fabric:${VanillaFiles.VERSION}").configurations.named("addonJoinCheckFixture"))
    mapOf(Side.NEOFORGE to "neoforge", Side.FABRIC to "fabric").forEach { (side, name) ->
        val loader = project(":$name:${VanillaFiles.VERSION}")
        loader(side, loader.tasks.named<JavaExec>("runClient"), loader.tasks.named<JavaExec>("runServer"))
    }
}

tasks.register<JoinCheckPrepare>("joinCheckPrepare") {
    group = "verification"
    description = "Resolves the dependencies of every join check cell and downloads the vanilla files. Run it through scripts/headless."
    scratch = layout.buildDirectory.dir("join-check-prepare")
    dependsOn(project(":fabric:${VanillaFiles.VERSION}").configurations.named("addonJoinCheckFixture"))
    listOf("neoforge", "fabric").forEach { name ->
        val loader = project(":$name:${VanillaFiles.VERSION}")
        listOf("runClient", "runServer").forEach { run ->
            dependsOn(provider { loader.tasks.named<JavaExec>(run).get().let { listOf(it.taskDependencies, it.inputs.files) } })
        }
    }
}

repositories {
    mavenCentral()
}

val robotRunner = configurations.create("robotRunner") {
    description = "The runner of the robot checks, which is a process of its own"
    isCanBeConsumed = false
}

dependencies {
    robotRunner(project(":robot"))
}

val robotCheck = tasks.register<RobotCheck>("robotCheck") {
    group = "verification"
    description = "Plays the scenarios of robot/features with a real client and a real server. Run it through scripts/headless."
    cells = providers.gradleProperty("cells").orElse("")
    tags = providers.gradleProperty("robot.tags").orElse("")
    scenario = providers.gradleProperty("robot.scenario").orElse("")
    rounds = providers.gradleProperty("robot.rounds").map { value ->
        value.toIntOrNull()?.takeIf { it > 0 } ?: throw GradleException("robot.rounds must be a whole number above 0, not '$value'")
    }.orElse(1)
    features = layout.projectDirectory.dir("robot/features")
    outputDirectory = layout.buildDirectory.dir("robot-checks")
    runner.from(robotRunner)
    val neoforge = project(":neoforge:$publishMinecraft")
    loader("neoforge", neoforge.tasks.named<JavaExec>("runClient"), neoforge.tasks.named<JavaExec>("runServer"))
    addon.from(neoforge.configurations.named("addonRobotFixture"))
    integration(Integration.PIXELMON, neoforge.configurations.named("robotPixelmon"), neoforge.configurations.named("addonRobotPixelmonFixture"))
}

tasks.register("robotCheckPrepare") {
    group = "verification"
    description = "Compiles and downloads everything that robotCheck needs. scripts/headless runs it in a container of its own, because the compilers and the games together need more than 8 GiB."
    dependsOn(provider { robotCheck.get().let { listOf(it.taskDependencies, it.inputs.files) } })
    val files = files(robotRunner, provider { robotCheck.get().downloads.get() })
    doLast {
        files.files
    }
}
