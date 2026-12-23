import de.waterdu.atlantis.addon.gradle.remote.ArclightInstaller
import de.waterdu.atlantis.addon.gradle.remote.ArclightLauncher
import de.waterdu.atlantis.addon.gradle.remote.DownloadFile
import de.waterdu.atlantis.addon.gradle.remote.ManagedInstall
import de.waterdu.atlantis.addon.gradle.remote.PrivateFiles
import de.waterdu.atlantis.addon.gradle.remote.RunFile
import de.waterdu.atlantis.addon.gradle.remote.RunFiles
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import java.security.SecureRandom
import java.util.Base64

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

fun download(name: String, file: RunFile, checksum: String) = tasks.register<DownloadFile>("download${name.upperCaseFirst()}") {
    group = "arclight"
    url = file.url
    sha256 = commonMod.prop(checksum)
    destination = arclightDownloads.map { it.file(file.fileName) }
}

val downloadArclight = download(
    "arclight",
    RunFiles.arclight(commonMod.prop("arclight_release"), commonMod.prop("arclight_build"), arclightLoader, commonMod.mc),
    "arclight_${arclightLoader}_sha256"
)

val pluginDownloads = if (arclightEconomy == "vault") {
    listOf(
        download("vaultPlugin", RunFiles.vault(commonMod.prop("vault_plugin_version")), "vault_plugin_sha256"),
        download("essentialsXPlugin", RunFiles.essentialsx(commonMod.prop("essentialsx_version")), "essentialsx_sha256")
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
        ManagedInstall.install(runDir, mapOf("mods" to mods, "plugins" to plugins))
        ArclightInstaller.seed(arclightJar.get().asFile, runDir, arclightLoader)

        runDir.resolve("eula.txt").writeText("eula=true\n")
        val passwordFile = runDir.resolve("rcon.password")
        val hasPassword = passwordFile.isFile && passwordFile.length() > 0
        PrivateFiles.ownerOnly(passwordFile.toPath(), logger::warn)
        if (!hasPassword) {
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

        PrivateFiles.ownerOnly(properties.toPath(), logger::warn)
        properties.writeText(lines.joinToString("\n") + "\n")
    }
}

tasks.register<JavaExec>("runArclightServer") {
    group = "arclight"
    description = "Runs an Arclight ($arclightLoader) server with Atlantis and the $arclightEconomy economy installed."
    dependsOn(prepareArclightServer)

    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    maxHeapSize = "4G"
    ArclightLauncher.configure(this, downloadArclight.flatMap { it.destination }, arclightRunDir)
}
