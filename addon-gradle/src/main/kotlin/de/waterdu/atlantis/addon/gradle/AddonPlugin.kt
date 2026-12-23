package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.lang.registerLangClass
import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.RestoreUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UploadUpdateJson
import de.waterdu.atlantis.addon.gradle.runs.AddonClientElements
import de.waterdu.atlantis.addon.gradle.runs.AddonRunsExtension
import de.waterdu.atlantis.addon.gradle.runs.AddonStop
import de.waterdu.atlantis.addon.gradle.runs.ArclightRuns
import de.waterdu.atlantis.addon.gradle.runs.Cell
import de.waterdu.atlantis.addon.gradle.runs.FabricRuns
import de.waterdu.atlantis.addon.gradle.runs.GenerateAddonIdeaRuns
import de.waterdu.atlantis.addon.gradle.runs.IntegrationArtifacts
import de.waterdu.atlantis.addon.gradle.runs.PrepareAddonRun
import de.waterdu.atlantis.addon.gradle.runs.RecordActiveRun
import de.waterdu.atlantis.addon.gradle.runs.RunFolders
import de.waterdu.atlantis.addon.gradle.runs.RunNetwork
import de.waterdu.atlantis.addon.gradle.runs.RunSourceSets
import de.waterdu.atlantis.addon.gradle.runs.Side
import groovy.json.JsonSlurper
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.Usage
import org.gradle.api.logging.Logger
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.tasks.SourceSet
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.maven
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.language.jvm.tasks.ProcessResources
import java.io.File
import java.net.URI

/**
 * Sets up an addon project. The plugin compiles against vanilla Minecraft with Mojang mappings and Parchment, and
 * against Atlantis' common API. It builds a Mojang-named jar. It adds a server run and a client run for each selected
 * cell of the run matrix (see below). Each run loads the addon through Trident. A server run loads only `main`, as a
 * dedicated server does. A client run loads `main`, `client` and the list of the client classes: the dev runs from
 * their output folders, and the production runs as the jar. A client run does not watch the dev addon for changes.
 *
 * The build runs Atlantis' annotation processors. They check the addon's Atlantis annotations, such as an
 * `@Addon.Setup` method that is not static, and its message records: each `AddonMessage` is a record whose components
 * Atlantis can send, each `AddonRequest` gives a reply type that Atlantis can send, and no two messages have one ID.
 *
 * Every addon has two source sets, as Loom's split source sets make them: `main`, which compiles against the classes of
 * the server only, and `client`, which also sees the client classes of Minecraft and the classes of `main`. The jar holds
 * both. `generateClientClasses` writes the list of the client classes, `META-INF/atlantis/client-classes.txt`, into the
 * jar, so that a dedicated server leaves them out. It writes no list for an addon without client classes, fails if
 * `addon.json` has `"client": "none"` (the default) and the source set has classes, and fails if a client class
 * declares a synced value or calls `get` or `set` of one, which use the server. It fails for a synced value in `main` that
 * Atlantis cannot read from the bytecode. It also fails if a mixin config that `addon.json` lists has a client class in
 * its `mixins` or `server` list, because a dedicated server does not have the class. In the `client` source set,
 * Atlantis' processors refuse `@Addon` classes and their methods and message records, which must be in `main`.
 *
 * Loom marks the client classes of Minecraft with Fabric Loader's `@Environment(EnvType.CLIENT)`. Fabric Loader is not
 * on the compile class path of an addon, so `javac` would warn about an unknown enum constant at each client
 * compilation. The plugin puts a small jar with only `EnvType` and `Environment`, copied from Fabric Loader, on
 * `clientCompileOnly`. Client code can use no other class of Fabric Loader, and `generateClientClasses` fails if a client
 * class names a Fabric type outside that annotation, because NeoForge does not have it.
 *
 * Mixins stay in Mojang names without a refmap. NeoForge runs on Mojang names, and Atlantis itself remaps addons for
 * Fabric production. Thus, the plugin turns off Loom's mixin annotation processor.
 *
 * The `addonFile` task writes `build/libs/<name>-<version>.addon`, a copy of the jar for the `mods` folder of a server,
 * where the loaders do not see it. With `addon { addonFile = true }` (or `-Paddon.addonFile`), `build` writes it too.
 * The jar stays the artifact that other projects and the Maven publication use.
 *
 * Versions default to the Atlantis release that this plugin was built with. The Gradle property `addon.<key>` overrides
 * each version of [AddonVersions] but `group` and `moddevgradle`, for example `addon.atlantis` or `addon.fabricApi`.
 *
 * The settings plugin `de.waterdu.atlantis.addon.settings` selects the cells of the run matrix in `addonRuns { }`. This
 * plugin reads the selection, or Fabric with no integration if the settings plugin is not applied. Each selected cell
 * gets a prepare task, `prepareAddonRun<cell>`, which writes the cell's game folders in `run/<cell>` (see
 * [PrepareAddonRun] and [RunFolders]), and its runs, `runAddonServer<cell>` and `runAddonClient<cell>`. [FabricRuns]
 * adds the runs of the Fabric cells and the Fabric clients of the Arclight Fabric cells, and [ArclightRuns] the servers
 * of the Arclight cells. The Fabric dev servers run on the source set `addonRun`, whose class path extends that of
 * `main`, and the Fabric dev clients on `addonRunClient`, whose class path extends that of `client`, so that a client
 * gets the client half of each mod that Loom splits. The addon itself is on neither class path. The hidden project
 * `:addon-runs-neoforge` ([NeoForgeRunsPlugin]) has the runs of the NeoForge cells and the NeoForge clients of the
 * Arclight NeoForge cells. It gets the output folders of `client` and the list from the configuration
 * `addonClientElements`. Each dev run builds the list of the client classes first, so that its checks fail the run
 * too. The addons that this addon depends on go in the `addonRuntime` configuration, and each prepare task installs
 * them on its server. [RunNetwork] gives the ports of the cells and the address of the servers, from the Gradle
 * properties `addon.runs.basePort` and `addon.runs.serverIp`. `addonStop` stops the server of the active cell over
 * RCON, and `addonReload` reloads the addon on it. Both take `--cell` to name another cell, and `addonStop --all` stops
 * each running server. At an IntelliJ sync, [GenerateAddonIdeaRuns] writes the run configurations of the runs that are
 * Gradle tasks, deletes the run configurations of the plugin before cells once, and deletes those of cells that are no
 * longer selected.
 *
 * The `addon { updates { } }` extension configures the addon's update JSON. `generateUpdateJson` writes it to
 * `build/addon/updates/<id>.json`, and `uploadUpdateJson` uploads it over SFTP. The upload reads the Gradle properties
 * `addon.updates.sftp.host`, `.port`, `.user`, `.password` and `.path`, or the `waterdude.sftp.*` properties, for example
 * from `~/.gradle/gradle.properties`, see [UpdateSftpSettings]. Without a path, the upload fails. `restoreUpdateJson`,
 * which runs before each upload, restores a file whose upload was interrupted. `-PnewUpdateJson` starts a new update JSON
 * when the URL is not set or the file does not exist yet.
 *
 * The `addon { hotswap { } }` extension configures hotswap for the server runs. By default, a server run loads
 * Atlantis' agent with `-javaagent` and turns on Trident's hotswap, reload and file watcher. It does not turn on Mixin's
 * own hotswap mode, because that mode does not work with Trident's reload. With `jbr = true`, the Gradle tasks of the
 * server runs use a JetBrains Runtime with enhanced class redefinition. `addonReload` compiles the addon, sends
 * `atlantis trident reload <id>` to the running server over RCON and waits for the result.
 *
 * `generateLangClass` writes the lang class of `src/main/resources/META-INF/atlantis/lang.toml`, with the `id` of
 * `addon.json` as its mod ID. `addon { lang { packageName, className } }` sets its package (by default the group of the
 * project) and its name (by default `Strings`).
 */
class AddonPlugin : Plugin<Project> {

    /**
     * Applies the plugin to an addon project.
     *
     * @param project the addon project
     */
    override fun apply(project: Project) = with(project) {
        pluginManager.apply("java")
        pluginManager.apply("fabric-loom")
        val loom = extensions.getByType<LoomGradleExtensionAPI>()
        loom.splitEnvironmentSourceSets()
        pluginManager.apply(PermissionsPlugin::class.java)

        val versions = AddonVersions.load { findProperty(it)?.toString() }
        val runs = AddonRunsExtension.find(gradle)
        val cells = AddonRunsExtension.cellsOf(gradle)
        val network = runs?.network ?: RunNetwork.load { findProperty(it)?.toString() }
        logger.info("Addon run cells: ${cells.joinToString()}")
        val addon = extensions.create<AddonExtension>("addon")
        val updates = addon.updates
        val hotswap = addon.hotswap
        addon.addonFile.convention(providers.gradleProperty("addon.addonFile").map { it != "false" }.orElse(false))
        hotswap.enabled.convention(providers.gradleProperty("addon.hotswap.enabled").map { it != "false" }.orElse(true))
        hotswap.jbr.convention(providers.gradleProperty("addon.hotswap.jbr").map { it != "false" }.orElse(false))
        hotswap.watch.convention(true)
        updates.minecraft.convention(listOf(versions.minecraft))
        updates.recommended.convention(provider { UpdateJson.isRecommendedByDefault(version.toString()) })

        repositories.apply {
            mavenLocal()
            mavenCentral()
            maven("https://maven.fabricmc.net/") { name = "Fabric" }
            exclusiveContent {
                forRepository { maven("https://maven.parchmentmc.org") { name = "ParchmentMC" } }
                filter { includeGroup("org.parchmentmc.data") }
            }
            maven("https://waterdu.de/maven") {
                name = "Waterdude"
                content { includeGroupAndSubgroups(versions.group) }
            }
            maven("https://maven.impactdev.net/repository/development/") {
                name = "ImpactDev"
                content { includeGroup("com.cobblemon") }
            }
            maven("https://api.modrinth.com/maven") {
                name = "Modrinth"
                content { includeGroup("maven.modrinth") }
            }
        }

        extensions.configure<JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(versions.java))
        }

        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(versions.java)
        }

        loom.mixin.useLegacyMixinAp.set(false)
        dependencies.apply {
            add("minecraft", "com.mojang:minecraft:${versions.minecraft}")
            add("mappings", loom.layered {
                officialMojangMappings()
                parchment("org.parchmentmc.data:parchment-${versions.minecraft}:${versions.parchment}@zip")
            })
            add("compileOnly", "org.jspecify:jspecify:1.0.0")

            add("modLocalRuntime", "net.fabricmc:fabric-loader:${versions.fabricLoader}")
            add("modLocalRuntime", "net.fabricmc.fabric-api:fabric-api:${versions.fabricApi}+${versions.minecraft}")
            add("modLocalRuntime", "${versions.group}:atlantis-fabric:${versions.atlantisArtifact}")
        }

        addAtlantisCommon(versions)
        AddonTests.configure(this)
        AddonFile.configure(this, addon.addonFile)
        configureLang(addon.lang)
        configureArtifact(versions, updates)
        configureClient(versions)
        val runSourceSets = configureRuns()
        configureCells(cells, versions, network, runs)
        val ideaRuns = GenerateAddonIdeaRuns.register(this)
        FabricRuns.configure(this, cells, versions, network, hotswap, runSourceSets, ideaRuns)
        ArclightRuns.configure(this, cells, versions, hotswap, ideaRuns)
        configureUpdates(updates)
    }

    /**
     * Adds the `addonRuntime` configuration, the prepare task and the [RecordActiveRun] task of each selected cell and
     * `addonStop`, and points `addonReload` at the cells. It reads the cells at configuration time only, and gives the
     * tasks what they need as inputs, so that a reused configuration cache still targets the right cell.
     *
     * @param cells the selected cells
     * @param versions the versions of the runs
     * @param network the ports and the server address of the runs
     * @param runs the `addonRuns { }` extension, or `null` if the build does not apply the settings plugin
     */
    private fun Project.configureCells(cells: Set<Cell>, versions: AddonVersions, network: RunNetwork, runs: AddonRunsExtension?) {
        val addonRuntime = configurations.create(ADDON_RUNTIME) {
            isTransitive = false
            isCanBeConsumed = false
            isCanBeResolved = true
            description = "The addons that this addon depends on. Each prepare task installs them into config/atlantis/trident of its server."
        }
        val classPathModules = Side.entries.associateWith { side ->
            provider {
                configurations.filter { IntegrationArtifacts.isOnClassPath(it.name, side) }
                    .flatMap { it.allDependencies }
                    .mapNotNull { IntegrationArtifacts.moduleOfNotation(it) }
                    .toSet()
            }
        }
        val prepares = cells.map { cell -> PrepareAddonRun.register(this, cell, versions, network, runs, classPathModules::getValue, addonRuntime) }
        prepares.forEachIndexed { index, prepare ->
            prepare.configure { mustRunAfter(prepares.take(index)) }
        }
        cells.forEach { RecordActiveRun.register(this, it) }

        val cellIds = cells.map { it.id }.toSet()
        val activeRun = layout.buildDirectory.file(RunFolders.ACTIVE_RUN)
        tasks.register<AddonStop>("addonStop") {
            group = "addon"
            description = "Stops the server of the active cell, of the cell named with --cell, or with --all of each cell, over RCON."
            projectDirectory.set(layout.projectDirectory)
            this.cells.set(cellIds)
            this.activeRun.set(activeRun)
            basePort.set(network.basePort)
        }

        tasks.named<AddonReload>("addonReload") {
            projectDirectory.set(layout.projectDirectory)
            this.cells.set(cellIds)
            this.activeRun.set(activeRun)
            basePort.set(network.basePort)

            if (cells.any { it.loadsAddonJar }) {
                dependsOn(JavaPlugin.JAR_TASK_NAME)
            }
        }
    }

    /**
     * Registers `generateLangClass` with the `id` of `src/main/resources/addon.json` as the mod ID. The task reads the
     * ID only when it runs, and fails if the ID is missing and the addon has a lang file.
     *
     * @param lang the settings of the lang class
     */
    private fun Project.configureLang(lang: LangExtension) {
        LangPlugin.applyConventions(this, lang)
        val id = providers.fileContents(layout.projectDirectory.file("src/main/resources/$ADDON_JSON")).asText
            .map { text -> ((JsonSlurper().parseText(text) as? Map<*, *>)?.get("id") as? String).orEmpty() }
        lang.modId.set(id)
        lang.modId.disallowChanges()
        registerLangClass(lang.modId, lang.packageName, lang.className).configure {
            modIdSetting.set("an \"id\" in src/main/resources/$ADDON_JSON")
            packageNameSetting.set("addon { lang { packageName = ... } }")
        }
    }

    /**
     * Expands the tokens in `addon.json`, checks it, and makes the jar Mojang-named.
     *
     * @param versions the versions that the addon builds against
     * @param updates the settings of the addon's update JSON
     */
    private fun Project.configureArtifact(versions: AddonVersions, updates: AddonUpdatesExtension) {
        tasks.named<ProcessResources>("processResources") {
            val baseTokens = mapOf(
                "version" to project.version.toString(),
                "atlantisVersion" to versions.atlantis,
                "minecraftVersion" to versions.minecraft
            )
            val updatesUrl = updates.url
            val tokens = updatesUrl.map { baseTokens + (UPDATES_URL_TOKEN to it) }.orElse(baseTokens)
            inputs.properties(baseTokens)
            inputs.property(UPDATES_URL_TOKEN, updatesUrl).optional(true)
            filesMatching(ADDON_JSON) {
                filter { line -> tokens.get().entries.fold(line) { expanded, (key, value) -> expanded.replace("\${$key}", value) } }
            }
            doLast {
                checkAddonJson(destinationDir.resolve(ADDON_JSON), baseTokens.getValue("atlantisVersion"), updatesUrl.orNull, logger)
            }
        }

        tasks.named<Jar>("jar") {
            archiveClassifier.set("")
            destinationDirectory.set(layout.buildDirectory.dir("libs"))
        }

        tasks.matching { it.name == "remapJar" || it.name == "remapSourcesJar" }.configureEach {
            enabled = false
        }
    }

    /**
     * Sets up the `client` source set that Loom's split source sets add: passes the processor option
     * `atlantis.sourceSet=client` to its Java compilation, so that Atlantis' processors refuse code that must be in
     * `main`, puts Fabric Loader's `EnvType` and `Environment` on its compile class path, and adds
     * `generateClientClasses`, which refuses `main` classes that name the client package of Atlantis or declare a
     * synced value that Atlantis cannot read, and whose list of the client classes goes into the jar. `clientClasses`
     * depends on it, so that a mistake in the client classes fails a build of them, not only the jar. It also adds the
     * configuration `addonClientElements`, which gives the hidden NeoForge run project the output folders of `client` and
     * the folder of the list.
     *
     * @param versions the versions that the addon builds against
     */
    private fun Project.configureClient(versions: AddonVersions) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val client = sourceSets.getByName(CLIENT_SOURCE_SET)
        tasks.named<JavaCompile>(client.compileJavaTaskName) {
            options.compilerArgs.add("-A$SOURCE_SET_OPTION=$CLIENT_SOURCE_SET")
        }
        configureEnvironmentAnnotations(versions, client)

        val processResources = tasks.named<ProcessResources>("processResources")
        val generate = tasks.register<GenerateClientClasses>(GENERATE_CLIENT_CLASSES) {
            group = "addon"
            description = "Checks main for the client package of Atlantis and for synced values that Atlantis cannot read, checks the client classes, and writes the list of the classes of the client source set, which a dedicated server leaves out."
            dependsOn(processResources)
            classes.from(client.output.classesDirs)
            mainClasses.from(main.output.classesDirs)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(ADDON_JSON) }))
            resources.from(processResources.map { it.destinationDir })
            outputDirectory.set(layout.buildDirectory.dir(CLIENT_CLASSES_DIR))
        }

        tasks.named<Jar>("jar") {
            from(generate)
        }
        tasks.named(client.classesTaskName) { dependsOn(generate) }

        configurations.consumable(AddonClientElements.NAME) {
            description = "The output folders of the client source set and the folder of the list of client classes, which the client runs of the hidden NeoForge run project load."
            attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, AddonClientElements.USAGE)) }
            outgoing.artifacts(provider { client.output.classesDirs.files }) { builtBy(client.classesTaskName) }
            outgoing.artifacts(provider { listOfNotNull(client.output.resourcesDir) }) { builtBy(client.processResourcesTaskName) }
            outgoing.artifact(generate.flatMap { it.outputDirectory })
        }
    }

    /**
     * Puts a jar with only Fabric Loader's `net.fabricmc.api.EnvType` and `net.fabricmc.api.Environment` on the compile
     * class path of the `client` source set, so that `javac` knows the annotation that Loom puts on the client classes
     * of Minecraft. The jar takes the two classes from Fabric Loader. An IntelliJ sync makes the jar too.
     *
     * @param versions the versions that the addon builds against
     * @param client the `client` source set
     */
    private fun Project.configureEnvironmentAnnotations(versions: AddonVersions, client: SourceSet) {
        val loader = configurations.create(FABRIC_LOADER) {
            isTransitive = false
            isCanBeConsumed = false
            description = "Fabric Loader, from which the plugin takes EnvType and Environment for the compile class path of the client source set."
        }
        dependencies.add(FABRIC_LOADER, "net.fabricmc:fabric-loader:${versions.fabricLoader}")

        val annotations = tasks.register<EnvironmentAnnotationsJar>(ENVIRONMENT_ANNOTATIONS) {
            description = "Writes a jar with only EnvType and Environment of Fabric Loader, for the compile class path of the client source set."
            this.loader.from(loader)
            outputFile.set(layout.buildDirectory.file("addon/environment-annotations.jar"))
        }
        dependencies.add(client.compileOnlyConfigurationName, files(annotations))
        tasks.matching { it.name == IDEA_SYNC_TASK }.configureEach { dependsOn(annotations) }
    }

    /**
     * Adds the source sets of the Fabric dev runs and the `addonReload` task. The run class path of `addonRun`, for the
     * servers, extends the runtime class path of `main`, and that of `addonRunClient`, for the clients, extends the
     * runtime class path of `client`, so that the mods that the author adds there reach the runs, and a client gets the
     * client half of each mod that Loom splits. The addon is on neither class path, because Trident loads it from its
     * output folders. The `classes` task of each source set builds the classes that its runs load and the list of the
     * client classes. `addonReload` depends on `generateClientClasses` too, so that its checks run before the reload.
     * A server that watches the addon gets each compile without these checks; Trident itself refuses `main` classes
     * that name the client package of Atlantis there.
     *
     * @return the source sets
     */
    private fun Project.configureRuns(): RunSourceSets {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val client = sourceSets.getByName(CLIENT_SOURCE_SET)
        val addonRun = runSourceSet(ADDON_RUN, main, listOf(main))
        val addonRunClient = runSourceSet(ADDON_RUN_CLIENT, client, listOf(main, client))

        val processResources = tasks.named<ProcessResources>("processResources")
        tasks.register<AddonReload>("addonReload") {
            group = "addon"
            description = "Compiles the addon and asks the server of the active cell, or of the cell named with --cell, to reload it over RCON."
            dependsOn(main.classesTaskName, GENERATE_CLIENT_CLASSES)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(ADDON_JSON) }))
            action.convention("reload")
            force.convention(false)
        }
        return RunSourceSets(addonRun, addonRunClient)
    }

    /**
     * Adds a source set of the Fabric dev runs. Its run class path extends the runtime class path of another source
     * set. Its `classes` task builds the classes of the source sets that its runs load and the list of the client
     * classes, and makes its own empty output folders, which Fabric Loader needs on the class path.
     *
     * @param name the name of the source set
     * @param base the source set whose runtime class path the run class path extends
     * @param loaded the source sets whose classes the runs load
     * @return the source set
     */
    private fun Project.runSourceSet(name: String, base: SourceSet, loaded: List<SourceSet>): SourceSet {
        val sourceSet = extensions.getByType<SourceSetContainer>().create(name)
        configurations.named(sourceSet.runtimeClasspathConfigurationName) {
            extendsFrom(configurations.getByName(base.runtimeClasspathConfigurationName))
        }

        tasks.named(sourceSet.classesTaskName) {
            dependsOn(loaded.map { it.classesTaskName } + GENERATE_CLIENT_CLASSES)
            val outputDirs = provider { sourceSet.output.classesDirs.files + listOfNotNull(sourceSet.output.resourcesDir) }
            doLast {
                outputDirs.get().forEach { it.mkdirs() }
            }
        }

        return sourceSet
    }

    /**
     * Adds the `generateUpdateJson`, `restoreUpdateJson` and `uploadUpdateJson` tasks.
     *
     * @param settings the settings of the addon's update JSON
     */
    private fun Project.configureUpdates(settings: AddonUpdatesExtension) {
        val processResources = tasks.named<ProcessResources>("processResources")
        val addonVersion = provider { version.toString() }
        fun flag(name: String): Provider<Boolean> = providers.gradleProperty(name).map { it != "false" }.orElse(false)
        val sftp = UpdateSftpSettings { providers.gradleProperty(it) }

        val generate = tasks.register<GenerateUpdateJson>("generateUpdateJson") {
            group = "addon"
            description = "Merges this version into the addon's update JSON and writes it to build/addon/updates."
            dependsOn(processResources)
            url.set(settings.url)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(ADDON_JSON) }))
            version.set(addonVersion)
            homepage.set(settings.homepage)
            changelog.set(settings.changelog)
            changelogFile.set(settings.changelogFile)
            recommended.set(settings.recommended)
            minecraft.set(settings.minecraft)
            force.set(flag("force"))
            newFile.set(flag("newUpdateJson"))
            outputDirectory.set(layout.buildDirectory.dir(UPDATES_DIR))
        }

        val restore = tasks.register<RestoreUpdateJson>("restoreUpdateJson") {
            group = "addon"
            description = "Restores the update JSON on the SFTP server if its upload was interrupted. uploadUpdateJson runs it first. It changes the real server, unless -PdryRun is passed."
            remotePath.set(sftp.path)
            host.set(sftp.host)
            port.set(sftp.port)
            user.set(sftp.user)
            password.set(sftp.password)
            loginProperties.set(UpdateSftpSettings.PREFIX)
            dryRun.set(flag("dryRun"))
        }
        generate.configure { mustRunAfter(restore) }

        tasks.register<UploadUpdateJson>("uploadUpdateJson") {
            group = "addon"
            description = "Uploads the addon's update JSON over SFTP. It uploads to the real server, unless -PdryRun is passed."
            dependsOn(restore)
            updates.set(generate.flatMap { it.outputDirectory })
            remotePath.set(sftp.path)
            force.set(flag("force"))
            host.set(sftp.host)
            port.set(sftp.port)
            user.set(sftp.user)
            password.set(sftp.password)
            loginProperties.set(UpdateSftpSettings.PREFIX)
            dryRun.set(flag("dryRun"))
        }
    }

    /**
     * Checks the processed `addon.json`.
     *
     * @param file the processed `addon.json`
     * @param atlantis the version of Atlantis that the addon builds against
     * @param updatesUrl the URL set in `addon { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the file is missing or invalid
     */
    internal fun checkAddonJson(file: File, atlantis: String, updatesUrl: String?, logger: Logger) {
        if (!file.isFile) {
            throw GradleException("Addons need a $ADDON_JSON in src/main/resources, see $SCHEMAS/addon.schema.json")
        }

        val metadata = JsonSlurper().parse(file) as? Map<*, *> ?: throw GradleException("$ADDON_JSON must be a JSON object")
        val id = metadata["id"] as? String
        if (id == null || !ID.matches(id)) {
            throw GradleException("$ADDON_JSON has invalid id '$id', IDs may only contain [a-z0-9_.-]")
        }

        if (metadata["version"] !is String) {
            throw GradleException("$ADDON_JSON is missing a version")
        }

        schemaWarning(metadata["\$schema"], atlantis)?.let(logger::warn)
        checkUpdatesUrl(metadata[UPDATES_URL], updatesUrl, logger)
        checkClient(metadata[CLIENT])
        checkClientVersions(metadata[CLIENT_VERSIONS])

        val mixins = metadata["mixins"] ?: return
        if (mixins !is List<*> || mixins.any { it !is String }) {
            throw GradleException("$ADDON_JSON has invalid mixins, they must be a list of mixin config paths")
        }

        mixins.filterIsInstance<String>().filterNot { file.resolveSibling(it).isFile }.takeIf { it.isNotEmpty() }?.let { missing ->
            throw GradleException("$ADDON_JSON lists mixin configs that aren't in src/main/resources: ${missing.joinToString()}")
        }
    }

    /**
     * Finds a `$schema` of `addon.json` that is the schema of another Atlantis version.
     *
     * @param value the value of `$schema`, or `null` if it is missing
     * @param atlantis the version of Atlantis that the addon builds against
     * @return the warning, or `null` if the schema fits
     */
    internal fun schemaWarning(value: Any?, atlantis: String): String? {
        val expected = "$SCHEMAS/addon-${atlantis.substringBefore('+')}.schema.json"
        if (value !is String || !value.startsWith("$SCHEMAS/addon-") || value == expected) {
            return null
        }
        return "$ADDON_JSON has the \$schema '$value', but the addon builds against Atlantis $atlantis. Use $expected"
    }

    /**
     * Checks the `updates_url` of `addon.json` and warns if it does not agree with the extension.
     *
     * @param value the value of `updates_url` in `addon.json`, or `null` if it is missing
     * @param expected the URL set in `addon { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the value is not an HTTP or HTTPS URL
     */
    private fun checkUpdatesUrl(value: Any?, expected: String?, logger: Logger) {
        if (value == null) {
            if (expected != null) {
                logger.warn("addon.updates.url is set, but $ADDON_JSON has no $UPDATES_URL, so Atlantis can't check the addon for updates. Add \"$UPDATES_URL\": \"\${$UPDATES_URL_TOKEN}\"")
            }
            return
        }

        if (value !is String) {
            throw GradleException("$ADDON_JSON has invalid $UPDATES_URL, it must be a URL string")
        }

        if ("\${$UPDATES_URL_TOKEN}" in value) {
            throw GradleException("$ADDON_JSON uses \${$UPDATES_URL_TOKEN}, but addon.updates.url isn't set")
        }

        val uri = runCatching { URI(value) }.getOrNull()
        if (uri == null || uri.scheme !in HTTP_SCHEMES || uri.host == null) {
            throw GradleException("$ADDON_JSON has invalid $UPDATES_URL '$value', it must be an http or https URL")
        }

        if (expected != null && expected != value) {
            logger.warn("$ADDON_JSON has $UPDATES_URL '$value', but addon.updates.url is '$expected'. generateUpdateJson reads and writes the file at addon.updates.url")
        }
    }

    /**
     * Checks the `client` value of `addon.json`.
     *
     * @param value the value, or `null` if it is missing
     * @throws GradleException if the value is not `none`, `optional` or `required`
     */
    private fun checkClient(value: Any?) {
        if (value != null && value !in CLIENT_PARTS) {
            throw GradleException("$ADDON_JSON has unknown $CLIENT value '$value', it must be one of ${CLIENT_PARTS.joinToString()}.")
        }
    }

    /**
     * Checks that the `client_versions` value of `addon.json` is a version range that Atlantis can read.
     *
     * @param value the value, or `null` if it is missing
     * @throws GradleException if the value is not a valid version range
     */
    private fun checkClientVersions(value: Any?) {
        if (value == null) {
            return
        }

        if (value !is String || !isVersionRange(value)) {
            throw GradleException("$ADDON_JSON has invalid $CLIENT_VERSIONS '$value', it must be a version range such as \">=1.2.0 <2.0.0\".")
        }
    }

    /**
     * Tells if a text is a version range in the syntax of Atlantis' `VersionRange`: space-separated constraints, with
     * `||` between alternatives. It accepts exactly what `VersionRange.parse` accepts, so it trims as Java does.
     *
     * @param range the text
     * @return `true` if Atlantis can read the range
     */
    private fun isVersionRange(range: String): Boolean =
        range.split("||").all { alternative -> alternative.trim(::isJavaSpace).split(WHITESPACE).filter { it.isNotEmpty() }.all(::isVersionConstraint) }

    /**
     * Tells if a text is one constraint of a version range: `*`, `x`, or a version with an optional `=`, `>`, `>=`,
     * `<`, `<=`, `~` or `^` in front. Each number of the version must fit in an `Int`.
     *
     * @param constraint the text, without spaces
     * @return `true` if Atlantis can read the constraint
     */
    private fun isVersionConstraint(constraint: String): Boolean {
        if (constraint == "*" || constraint.equals("x", ignoreCase = true)) {
            return true
        }

        val prefix = RANGE_PREFIXES.firstOrNull { constraint.startsWith(it) }.orEmpty()
        val version = VERSION.matchEntire(constraint.removePrefix(prefix).trim(::isJavaSpace)) ?: return false
        return version.groupValues.subList(1, VERSION_NUMBER_GROUPS + 1).flatMap { it.split('.') }.filter { it.isNotEmpty() }.all { it.toIntOrNull() != null }
    }

    /**
     * Tells if Java's `String.trim` removes a character. Kotlin's `trim` removes Unicode spaces instead.
     *
     * @param character the character
     * @return `true` if the character is a space or a control character before it
     */
    private fun isJavaSpace(character: Char): Boolean = character <= ' '

    private companion object {
        const val ADDON_JSON = "addon.json"
        const val SCHEMAS = "https://waterdu.de/atlantis/schemas"
        const val UPDATES_URL = "updates_url"
        const val CLIENT = "client"
        const val CLIENT_VERSIONS = "client_versions"
        const val UPDATES_URL_TOKEN = "updatesUrl"
        const val UPDATES_DIR = "addon/updates"
        const val ADDON_RUN = "addonRun"
        const val ADDON_RUN_CLIENT = "addonRunClient"
        const val FABRIC_LOADER = "addonFabricLoader"
        const val ENVIRONMENT_ANNOTATIONS = "environmentAnnotationsJar"
        const val IDEA_SYNC_TASK = "ideaSyncTask"
        const val ADDON_RUNTIME = "addonRuntime"
        const val CLIENT_SOURCE_SET = "client"
        const val SOURCE_SET_OPTION = "atlantis.sourceSet"
        const val GENERATE_CLIENT_CLASSES = "generateClientClasses"
        const val CLIENT_CLASSES_DIR = "generated/atlantis/clientClasses"
        val ID = Regex("[a-z0-9_.-]+")
        val HTTP_SCHEMES = setOf("http", "https")
        val CLIENT_PARTS = listOf("none", "optional", "required")
        val RANGE_PREFIXES = listOf(">=", "<=", ">", "<", "=", "~", "^")
        val VERSION = Regex("v?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?((?:\\.\\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?")
        const val VERSION_NUMBER_GROUPS = 4
        val WHITESPACE = Regex("\\s+")
    }
}

/**
 * Adds Atlantis' common jar to the compile classpath, and to the processor path, so that the build runs Atlantis'
 * annotation processors.
 *
 * @param versions the versions that the addon builds against
 */
internal fun Project.addAtlantisCommon(versions: AddonVersions) {
    val common = "${versions.group}:atlantis-common:${versions.atlantisArtifact}"
    dependencies.add("modCompileOnly", common)
    dependencies.add("annotationProcessor", common)
}
