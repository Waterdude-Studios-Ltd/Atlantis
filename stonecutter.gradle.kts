import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.SftpTask
import de.waterdu.atlantis.addon.gradle.remote.UpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UploadUpdateJson
import joincheck.JoinCheck
import joincheck.JoinCheckPrepare
import joincheck.Side
import joincheck.VanillaFiles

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

val uploadMaven = tasks.register<UploadMaven>("uploadMaven") {
    group = "publishing"
    description = "Uploads the staged Atlantis (universal jar), loader and addon Gradle plugin artifacts to the Waterdude maven over SFTP."
    dependsOn(cleanMavenStaging, stageAddonGradle, "publishUniversalPublicationToStagingRepository")
    mustRunAfter(generateUpdateJson)
    listOf("common", "fabric", "neoforge").forEach { dependsOn(":$it:$publishMinecraft:publishAllPublicationsToStagingRepository") }

    connection()
    staging = layout.buildDirectory.dir(MAVEN_STAGING)
    schema = layout.projectDirectory.file("common/src/main/resources/schemas/addon.schema.json")
    mavenPath = providers.gradleProperty("waterdude.sftp.mavenPath")
    schemaPath = providers.gradleProperty("waterdude.sftp.schemaPath")
    repositoryUrl = providers.gradleProperty("waterdude.maven.url")
    indexOutput = mavenIndex
    force = flag("force")
}

val uploadUpdateJson = tasks.register<UploadUpdateJson>("uploadUpdateJson") {
    group = "publishing"
    description = "Uploads Atlantis' update JSON over SFTP."
    mustRunAfter(uploadMaven)
    connection()
    updates = generateUpdateJson.flatMap { it.outputDirectory }
    remotePath = providers.gradleProperty("waterdude.sftp.updatesPath")
    force = flag("force")
}

tasks.register("publishToMavenRemote") {
    group = "publishing"
    description = "Publishes Atlantis, its loader jars and the addon Gradle plugin to the Waterdude maven, and updates Atlantis' update JSON."
    dependsOn(generateUpdateJson, uploadMaven, uploadUpdateJson)
}

tasks.register<UpdateMavenIndex>("updateMavenIndex") {
    group = "publishing"
    description = "Regenerates the index page of the Waterdude maven from the artifacts on the server."

    connection()
    mavenPath = providers.gradleProperty("waterdude.sftp.mavenPath")
    repositoryUrl = providers.gradleProperty("waterdude.maven.url")
    output = mavenIndex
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
