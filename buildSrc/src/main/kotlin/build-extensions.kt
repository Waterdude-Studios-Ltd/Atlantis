import dev.kikugie.stonecutter.build.StonecutterBuildExtension
import dev.kikugie.stonecutter.controller.StonecutterControllerExtension
import org.gradle.api.Project
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.kotlin.dsl.*

val Project.mod: ModData get() = ModData(this)
fun Project.prop(key: String): String? = findProperty(key)?.toString()
fun String.upperCaseFirst() = replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it }

fun RepositoryHandler.strictMaven(url: String, alias: String, vararg groups: String) = exclusiveContent {
    forRepository { maven(url) { name = alias } }
    filter { groups.forEach(::includeGroup) }
}

val Project.stonecutterBuild get() = extensions.getByType<StonecutterBuildExtension>()
val Project.stonecutterController get() = extensions.getByType<StonecutterControllerExtension>()

val Project.common get() = requireNotNull(stonecutterBuild.node.sibling("common")) {
    "No common project for $project"
}
val Project.commonProject get() = rootProject.project(stonecutterBuild.current.project)

/**
 * The Kyori Adventure libraries that common compiles against, both loaders bundle and the POMs declare. The list holds
 * every transitive runtime dependency, because Fabric's `include` is not transitive. Gson is left out, because
 * Minecraft provides it.
 */
val Project.adventureLibraries: List<String> get() {
    val adventure = requireNotNull(prop("adventure_version")) { "Missing 'adventure_version'" }
    val examination = requireNotNull(prop("adventure_examination_version")) { "Missing 'adventure_examination_version'" }
    val option = requireNotNull(prop("adventure_option_version")) { "Missing 'adventure_option_version'" }
    return listOf(
        "adventure-api",
        "adventure-key",
        "adventure-text-minimessage",
        "adventure-text-serializer-gson",
        "adventure-text-serializer-json",
        "adventure-text-serializer-legacy",
        "adventure-text-serializer-plain",
    ).map { "net.kyori:$it:$adventure" } + listOf(
        "net.kyori:examination-api:$examination",
        "net.kyori:examination-string:$examination",
        "net.kyori:option:$option",
    )
}
val Project.commonMod get() = commonProject.mod

val Project.loader: String? get() = prop("loader")

/**
 * Publishes [jar] as `<group>.atlantis:<artifact>:<version>+<mc>` to the staging repository in the root build
 * directory. The root `publishToMavenRemote` task uploads it from there to the Waterdude maven.
 * Loom removes jar-in-jar from mods that it remaps for development. Thus, the POM declares the dependencies of
 * [bundled] as runtime dependencies. The POM declares [api] as compile dependencies, because the public API of
 * Atlantis uses their types. A dependency in both lists is declared once, as a compile dependency. Both lists must
 * hold every transitive dependency, because the POM excludes the transitive dependencies of each entry.
 */
fun Project.publishAtlantis(
    artifact: String,
    jar: String = "remapJar",
    sources: String? = null,
    bundled: String? = null,
    api: List<String> = emptyList()
) {
    pluginManager.apply("maven-publish")
    extensions.configure<PublishingExtension> {
        publications.create<MavenPublication>("atlantis") {
            groupId = "${commonMod.group}.atlantis"
            artifactId = artifact
            version = "${commonMod.version}+${commonMod.mc}"
            artifact(tasks.named(jar))
            sources?.let { artifact(tasks.named(it)) { classifier = "sources" } }
            pom {
                name = "${commonMod.name} ($artifact)"
                description = commonMod.description
                url = commonMod.homepage
                licenses {
                    commonMod.license.split(",").map { it.trim() }.forEach { license ->
                        license { name = license }
                    }
                }
                developers {
                    developer { name = commonMod.author }
                }
                scm {
                    url = commonMod.github
                }
            }
            if (bundled != null || api.isNotEmpty()) {
                pom.withXml {
                    val dependencies = asNode().appendNode("dependencies")
                    api.forEach { coordinate ->
                        val (group, name, version) = coordinate.split(":")
                        dependencies.appendNode("dependency").apply {
                            appendNode("groupId", group)
                            appendNode("artifactId", name)
                            appendNode("version", version)
                            appendNode("scope", "compile")
                            appendNode("exclusions").appendNode("exclusion").apply {
                                appendNode("groupId", "*")
                                appendNode("artifactId", "*")
                            }
                        }
                    }

                    val declared = api.map { it.substringBeforeLast(":") }.toSet()
                    val runtime = bundled?.let { configurations.getByName(it).allDependencies }.orEmpty()
                    runtime.filter { "${it.group}:${it.name}" !in declared }.forEach { dependency ->
                        dependencies.appendNode("dependency").apply {
                            appendNode("groupId", dependency.group)
                            appendNode("artifactId", dependency.name)
                            appendNode("version", dependency.version)
                            appendNode("scope", "runtime")
                            appendNode("exclusions").appendNode("exclusion").apply {
                                appendNode("groupId", "*")
                                appendNode("artifactId", "*")
                            }
                        }
                    }
                }
            }
        }
        repositories {
            maven(rootProject.layout.buildDirectory.dir(MAVEN_STAGING)) { name = "Staging" }
        }
    }

    tasks.matching { it.name.endsWith("ToStagingRepository") }.configureEach {
        mustRunAfter(":cleanMavenStaging")
    }
}

const val MAVEN_STAGING = "maven-staging"

/**
 * The configuration through which each loader module gives its jar to the universal jar of the root project.
 */
const val LOADER_JAR = "loaderJar"

/**
 * Gives the jar that [jar] builds to the universal jar of the root project, through the [LOADER_JAR] configuration.
 * The root project resolves it, so Gradle builds the jar first.
 */
fun Project.offerLoaderJar(jar: String) {
    offerJar(LOADER_JAR, jar)
}

/**
 * The configuration through which the NeoForge module gives the jar of its FML locators to the universal jar of the
 * root project.
 */
const val LOCATOR_JAR = "locatorJar"

/**
 * Gives the jar that [jar] builds to the root project, through a consumable configuration.
 *
 * @param configurationName the name of the configuration to create
 * @param jar the name of the task that builds the jar
 */
fun Project.offerJar(configurationName: String, jar: String) {
    val configuration = configurations.create(configurationName) {
        isCanBeConsumed = true
        isCanBeResolved = false
    }
    artifacts.add(configuration.name, tasks.named(jar))
}

@JvmInline
value class ModData(private val project: Project) {
    val id: String get() = modProp("id")
    val name: String get() = modProp("name")
    val version: String get() = modProp("version")
    val group: String get() = modProp("group")
    val author: String get() = modProp("author")
    val description: String get() = modProp("description")
    val license: String get() = modProp("license")
    val github: String get() = modProp("github")
    val homepage: String get() = modProp("homepage")
    val updatesUrl: String get() = modProp("updatesUrl")
    val mc: String get() = depOrNull("minecraft") ?: project.stonecutterBuild.current.version
    val pixelmon: String get() = prop("pixelmon_version")
    val cobblemon: String get() = prop("cobblemon_version")
    val impactor: String get() = prop("impactor_version")
    val fpapi: String get() = prop("fpapi_version")
    val vault: String get() = prop("vault_version")

    fun propOrNull(key: String) = project.prop(key)
    fun prop(key: String) = requireNotNull(propOrNull(key)) { "Missing '$key'" }
    fun modPropOrNull(key: String) = project.prop("mod.$key")
    fun modProp(key: String) = requireNotNull(modPropOrNull(key)) { "Missing 'mod.$key'" }
    fun depOrNull(key: String): String? = project.prop("deps.$key")?.takeIf { it.isNotEmpty() && it != "" }
    fun dep(key: String) = requireNotNull(depOrNull(key)) { "Missing 'deps.$key'" }
    fun modrinth(name: String, version:String) = "maven.modrinth:$name:$version"
}

/**
 * JVM arguments that send the web requests of each client that uses the default proxy, as all of Atlantis does, to local
 * port 9, which is normally closed. Tests and GameTests must not need the internet: such a request, for example a skin
 * lookup at a login, fails at once and reaches no server. A client with a proxy setting of its own, as authlib of the game
 * has, and a plain socket are not stopped. Requests to the local machine go through as usual.
 */
val offlineArguments: List<String> = listOf("http", "https").flatMap { listOf("-D$it.proxyHost=127.0.0.1", "-D$it.proxyPort=9") }
