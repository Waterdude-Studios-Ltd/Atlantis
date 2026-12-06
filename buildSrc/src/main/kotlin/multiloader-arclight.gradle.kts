import groovy.json.JsonSlurper
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipFile

/**
 * The connect timeout of the installer download, in milliseconds.
 */
val DOWNLOAD_CONNECT_TIMEOUT = 20_000

/**
 * The read timeout of the installer download, in milliseconds.
 */
val DOWNLOAD_READ_TIMEOUT = 60_000

plugins {
    id("java")
}

val arclightLoader = requireNotNull(loader) { "No loader set for $project" }
val arclightEconomy = (findProperty("arclight.economy")?.toString() ?: "vault").lowercase()
require(arclightEconomy in setOf("vault", "impactor")) {
    "Unknown arclight.economy '$arclightEconomy', expected 'vault' or 'impactor'"
}

val arclightRunDir = layout.projectDirectory.dir("arclight-run")
val arclightDownloads = layout.buildDirectory.dir("arclight/downloads")

fun download(name: String, url: String, fileName: String) = tasks.register<DownloadFile>("download${name.upperCaseFirst()}") {
    group = "arclight"
    this.url = url
    destination = arclightDownloads.map { it.file(fileName) }
}

val arclightJarName = "arclight-$arclightLoader-${commonMod.mc}-${commonMod.prop("arclight_build")}.jar"
val downloadArclight = download(
    "arclight",
    "https://github.com/IzzelAliz/Arclight/releases/download/${commonMod.prop("arclight_release")}/$arclightJarName",
    arclightJarName
)

val pluginDownloads = if (arclightEconomy == "vault") {
    val vault = commonMod.prop("vault_plugin_version")
    val essentials = commonMod.prop("essentialsx_version")
    listOf(
        download("vaultPlugin", "https://github.com/MilkBowl/Vault/releases/download/$vault/Vault.jar", "Vault-$vault.jar"),
        download("essentialsXPlugin", "https://github.com/EssentialsX/Essentials/releases/download/$essentials/EssentialsX-$essentials.jar", "EssentialsX-$essentials.jar")
    )
} else {
    emptyList()
}

val arclightMods: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    if (arclightEconomy == "impactor") {
        arclightMods(commonMod.modrinth("impactor", "${commonMod.impactor}+${commonMod.mc}-${if (arclightLoader == "fabric") "Fabric" else "Neoforge"}"))
    }

    if (arclightLoader == "fabric") {
        arclightMods("net.fabricmc.fabric-api:fabric-api:${commonMod.dep("fabric_api")}+${commonMod.mc}")
    }
}

/**
 * Places the loader installer Arclight wants on first launch into the server directory, because Arclight's own
 * download mirror is unreachable. The download times out, and it is written under a `.part` name first, so a broken
 * download leaves no bad file.
 */
fun seedArclightInstaller(arclightJar: File, runDir: File, loader: String) {
    val installer = ZipFile(arclightJar).use { zip ->
        zip.getInputStream(zip.getEntry("META-INF/installer.json")).use { JsonSlurper().parse(it) as Map<*, *> }
    }["installer"] as Map<*, *>
    val (url, target, hash) = if (loader == "fabric") {
        val version = installer["fabricLoader"]
        Triple(
            "https://maven.fabricmc.net/net/fabricmc/fabric-loader/$version/fabric-loader-$version.jar",
            runDir.resolve("libraries/net/fabricmc/fabric-loader/$version/fabric-loader-$version.jar"),
            installer["fabricLoaderHash"]
        )
    } else {
        val version = installer["neoforge"]
        Triple(
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/$version/neoforge-$version-installer.jar",
            runDir.resolve("neoforge-$version-installer.jar"),
            installer["neoforgeHash"]
        )
    }
    val sha1 = { file: File -> MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) } }
    if (target.isFile && sha1(target).equals(hash.toString(), ignoreCase = true)) {
        return
    }

    target.parentFile.mkdirs()
    val partial = File(target.parentFile, "${target.name}.part")
    val connection = URI(url).toURL().openConnection().apply {
        connectTimeout = DOWNLOAD_CONNECT_TIMEOUT
        readTimeout = DOWNLOAD_READ_TIMEOUT
    }
    connection.getInputStream().use { input -> partial.outputStream().use { input.copyTo(it) } }
    Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

val modJar = tasks.named<AbstractArchiveTask>(if (arclightLoader == "fabric") "remapJar" else "jar").flatMap { it.archiveFile }

val prepareArclightServer = tasks.register("prepareArclightServer") {
    group = "arclight"
    description = "Installs Atlantis and the $arclightEconomy economy into the Arclight server directory."

    val runDir = arclightRunDir.asFile
    val mods = files(modJar, arclightMods)
    val plugins = files(pluginDownloads)
    val arclightJar = downloadArclight.flatMap { it.destination }
    inputs.files(mods, plugins)
    inputs.file(arclightJar)
    outputs.upToDateWhen { false }

    doLast {
        val manifest = runDir.resolve(".atlantis-managed")
        if (manifest.isFile) {
            manifest.readLines().filter { it.isNotBlank() }.forEach { runDir.resolve(it).delete() }
        }

        val installed = mutableListOf<String>()
        fun install(files: Iterable<File>, folder: String) = files.forEach { file ->
            val target = runDir.resolve("$folder/${file.name}")
            file.copyTo(target, overwrite = true)
            installed += "$folder/${file.name}"
        }
        install(mods, "mods")
        install(plugins, "plugins")
        manifest.writeText(installed.joinToString("\n"))
        seedArclightInstaller(arclightJar.get().asFile, runDir, arclightLoader)

        runDir.resolve("eula.txt").writeText("eula=true\n")
        val passwordFile = runDir.resolve("rcon.password")
        if (!passwordFile.isFile) {
            val bytes = ByteArray(18).also { SecureRandom().nextBytes(it) }
            passwordFile.writeText(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        }

        val properties = runDir.resolve("server.properties")
        val values = linkedMapOf(
            "online-mode" to "false",
            "server-ip" to "127.0.0.1",
            "enable-rcon" to "true",
            "rcon.port" to "25575",
            "rcon.password" to passwordFile.readText().trim(),
            "motd" to "Atlantis Arclight ($arclightLoader)"
        )
        val lines = if (properties.exists()) properties.readLines().toMutableList() else mutableListOf()
        for ((key, value) in values) {
            val index = lines.indexOfFirst { it.substringBefore('=').trim() == key }
            when {
                index < 0 -> lines.add("$key=$value")
                key == "server-ip" || key == "rcon.password" -> lines[index] = "$key=$value"
            }
        }

        properties.writeText(lines.joinToString("\n") + "\n")
    }
}

tasks.register<JavaExec>("runArclightServer") {
    group = "arclight"
    description = "Runs an Arclight ($arclightLoader) server with Atlantis and the $arclightEconomy economy installed."
    dependsOn(prepareArclightServer)

    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    classpath(downloadArclight.flatMap { it.destination })
    mainClass = "io.izzel.arclight.server.Launcher"
    maxHeapSize = "4G"
    args("nogui")

    workingDir(arclightRunDir)
    standardInput = System.`in`
}
