package joincheck

import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.gradle.api.logging.Logging
import java.io.File
import java.net.URI
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where [VanillaFiles] downloads from. Tests replace the addresses with local files.
 *
 * @property manifestUrl the address of Mojang's version manifest
 * @property mavenBase the address of Maven Central
 * @property assetsBase the address of the asset objects
 */
internal data class VanillaSources(
    val manifestUrl: String = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
    val mavenBase: String = "https://repo1.maven.org/maven2",
    val assetsBase: String = "https://resources.download.minecraft.net",
)

/**
 * A file of the vanilla client.
 *
 * @property name the Maven name of the library
 * @property url the address of the file
 * @property path the path below the library folder
 * @property sha1 the SHA-1 of the file, or `null` if the file `<url>.sha1` holds it
 */
internal data class LibraryFile(val name: String, val url: String, val path: String, val sha1: String?)

/**
 * What [VanillaFiles] did with the asset objects of an index. Each distinct hash counts once.
 *
 * @property present the objects that were already in the assets folder
 * @property copied the objects that were copied from the reuse folder
 * @property downloaded the objects that were downloaded
 */
internal data class AssetCounts(val present: Int, val copied: Int, val downloaded: Int)

/**
 * The vanilla server jar and client files of Minecraft 1.21.1, from Mojang's version metadata. Every download is
 * checked against its SHA-1, and files that are already in the cache folder and match are not downloaded again.
 */
object VanillaFiles {

    /** The Minecraft version. */
    const val VERSION = "1.21.1"

    /** The content of `options.txt` of a client game folder: it skips the first-run screens and lowers the load. */
    val GAME_OPTIONS: String = """
        onboardAccessibility:false
        renderDistance:2
        simulationDistance:5
        maxFps:30
        graphicsMode:0
        menuBackgroundBlurriness:0
        narrator:0
        soundCategory_master:0.0
        pauseOnLostFocus:false
        tutorialStep:none
        skipMultiplayerWarning:true
        joinedFirstServer:true
    """.trimIndent() + "\n"

    private const val LWJGL_ARM64_SUFFIX = "natives-linux-arm64"
    private const val ASSET_THREADS = 8
    private const val CONNECT_TIMEOUT_MILLIS = 30_000
    private const val READ_TIMEOUT_MILLIS = 60_000
    private val LOGGER = Logging.getLogger(VanillaFiles::class.java)

    /**
     * Downloads the vanilla server jar.
     *
     * @param cacheDir the cache folder
     * @return the server jar
     * @throws GradleException if a download does not match its SHA-1
     */
    fun serverJar(cacheDir: File): File = serverJar(cacheDir, VanillaSources())

    /**
     * Downloads the vanilla client and describes how to start it. The settings hold the libraries, the natives folder
     * and the arguments of a Mojang launch, and write [GAME_OPTIONS] into the game folder if it has no `options.txt`.
     * On `aarch64` and `arm64` the LWJGL natives come from Maven Central, because Mojang's metadata has none for them.
     * Add `--quickPlayMultiplayer` and the check properties with `withArgs` and `withSystemProperties`. An asset object
     * that [reuseAssets] holds with the right SHA-1 is copied from there instead of downloaded, such as from the assets
     * that Loom downloaded for the dev clients.
     *
     * @param cacheDir the cache folder
     * @param gameDir the game folder
     * @param arch the value of `os.arch` of the JVM that runs the client
     * @param reuseAssets an assets folder with an `objects` folder in Mojang's layout, or `null`
     * @return the launch settings
     * @throws GradleException if a download does not match its SHA-1
     */
    fun clientLaunch(cacheDir: File, gameDir: File, arch: String, reuseAssets: File? = null): LaunchSpec =
        clientLaunch(cacheDir, gameDir, arch, VanillaSources(), reuseAssets)

    /**
     * Downloads the vanilla server jar from the given sources.
     *
     * @param cacheDir the cache folder
     * @param sources where to download from
     * @return the server jar
     */
    internal fun serverJar(cacheDir: File, sources: VanillaSources): File {
        val version = versionJson(cacheDir, sources)
        val server = map(map(version["downloads"])["server"])

        return download(server["url"] as String, File(cacheDir, "server.jar"), server["sha1"] as String)
    }

    /**
     * Downloads the vanilla client from the given sources and describes how to start it.
     *
     * @param cacheDir the cache folder
     * @param gameDir the game folder
     * @param arch the value of `os.arch`
     * @param sources where to download from
     * @param reuseAssets an assets folder whose objects are copied instead of downloaded, or `null`
     * @return the launch settings
     */
    internal fun clientLaunch(cacheDir: File, gameDir: File, arch: String, sources: VanillaSources, reuseAssets: File?): LaunchSpec {
        val version = versionJson(cacheDir, sources)
        val client = map(map(version["downloads"])["client"])
        val clientJar = download(client["url"] as String, File(cacheDir, "client.jar"), client["sha1"] as String)

        val classpath = selectLibraries(version, "linux", arch, sources.mavenBase).map { downloadLibrary(it, cacheDir) } + clientJar

        val assetsDir = File(cacheDir, "assets")
        val index = map(version["assetIndex"])
        val indexId = index["id"] as String
        val indexFile = download(index["url"] as String, File(assetsDir, "indexes/$indexId.json"), index["sha1"] as String)
        val counts = downloadAssets(indexFile, assetsDir, sources.assetsBase, reuseAssets)
        LOGGER.lifecycle(
            "Join check: asset objects: {} distinct, {} present, {} copied from {}, {} downloaded.",
            counts.present + counts.copied + counts.downloaded, counts.present, counts.copied, reuseAssets ?: "no reuse folder", counts.downloaded,
        )

        val natives = File(cacheDir, "natives-$arch").also { it.mkdirs() }
        gameDir.mkdirs()
        val options = File(gameDir, "options.txt")
        if (!options.exists()) {
            options.writeText(GAME_OPTIONS)
        }

        return LaunchSpec(
            File(System.getProperty("java.home"), "bin/java").path,
            version["mainClass"] as String,
            classpath,
            listOf(
                "-Xmx2G",
                "-Djava.library.path=$natives",
                "-Djna.tmpdir=$natives",
                "-Dorg.lwjgl.system.SharedLibraryExtractPath=$natives",
                "-Dio.netty.native.workdir=$natives",
                "-Dminecraft.launcher.brand=atlantis-headless",
            ),
            listOf(
                "--username", "Vanilla",
                "--version", VERSION,
                "--gameDir", gameDir.absolutePath,
                "--assetsDir", assetsDir.absolutePath,
                "--assetIndex", indexId,
                "--uuid", "00000000000000000000000000000001",
                "--accessToken", "0",
                "--userType", "legacy",
                "--versionType", "release",
            ),
        )
    }

    /**
     * Downloads a library. A library without a SHA-1 in the metadata gets it from `<url>.sha1`, which stays next to the
     * library in the cache, so that a later run needs no connection.
     *
     * @param library the library
     * @param cacheDir the cache folder
     * @return the file of the library
     * @throws GradleException if the download does not match its SHA-1
     */
    internal fun downloadLibrary(library: LibraryFile, cacheDir: File): File {
        val dest = File(cacheDir, "libraries/${library.path}")
        if (library.sha1 != null) {
            return download(library.url, dest, library.sha1)
        }

        val saved = File(dest.path + ".sha1")
        val sha1 = (if (dest.isFile && saved.isFile) saved.readText() else readText(library.url + ".sha1")).trim().split(Regex("\\s+")).first()
        download(library.url, dest, sha1)
        saved.writeText(sha1)

        return dest
    }

    /**
     * Selects the libraries of a version for an operating system and architecture. A library without `rules` is
     * always used. With `rules`, the last matching rule decides; a rule with `features` never matches. On `aarch64` and
     * `arm64`, each `natives-linux` library of LWJGL becomes the `natives-linux-arm64` jar of Maven Central.
     *
     * @param version the version JSON
     * @param os the operating system name of Mojang's rules
     * @param arch the value of `os.arch`
     * @param mavenBase the address of Maven Central
     * @return the files of the class path, without the client jar
     */
    internal fun selectLibraries(version: Map<*, *>, os: String, arch: String, mavenBase: String): List<LibraryFile> {
        val arm = arch == "aarch64" || arch == "arm64"
        val files = mutableListOf<LibraryFile>()
        for (entry in list(version["libraries"])) {
            val library = map(entry)
            if (!allowed(library["rules"], os, arch)) {
                continue
            }

            val artifact = map(map(library["downloads"])["artifact"])
            if (artifact.isEmpty()) {
                continue
            }

            val name = library["name"] as String
            if (arm && name.startsWith("org.lwjgl:") && name.endsWith(":natives-linux")) {
                val parts = name.split(':')
                val path = "${parts[0].replace('.', '/')}/${parts[1]}/${parts[2]}/${parts[1]}-${parts[2]}-$LWJGL_ARM64_SUFFIX.jar"
                files += LibraryFile(name, "$mavenBase/$path", path, null)
            } else {
                files += LibraryFile(name, artifact["url"] as String, artifact["path"] as String, artifact["sha1"] as String)
            }
        }

        return files
    }

    /**
     * Checks the rules of a library.
     *
     * @param rules the `rules` value of the library, or `null`
     * @param os the operating system name
     * @param arch the value of `os.arch`
     * @return `true` if the library is used
     */
    internal fun allowed(rules: Any?, os: String, arch: String): Boolean {
        val list = rules as? List<*>
        if (list.isNullOrEmpty()) {
            return true
        }

        var result = false
        for (entry in list) {
            val rule = map(entry)
            val osRule = map(rule["os"])
            val matches = (osRule["name"] == null || osRule["name"] == os) &&
                (osRule["arch"] == null || osRule["arch"] == arch) &&
                rule["features"] == null
            if (matches) {
                result = rule["action"] == "allow"
            }
        }

        return result
    }

    /**
     * Computes the SHA-1 of a file.
     *
     * @param file the file
     * @return the SHA-1 as lowercase hex
     */
    internal fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
        }

        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Downloads a file to a temporary file, checks it and moves it into place. A cached file that matches is kept.
     *
     * @param url the address
     * @param dest the destination
     * @param sha1 the expected SHA-1, or `null` to accept any content and keep a cached file
     * @return the destination
     * @throws GradleException if the SHA-1 does not match
     */
    internal fun download(url: String, dest: File, sha1: String?): File {
        if (dest.isFile && (sha1 == null || sha1(dest) == sha1)) {
            return dest
        }

        dest.parentFile.mkdirs()
        val part = File(dest.path + ".part")
        open(url).getInputStream().use { Files.copy(it, part.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        if (sha1 != null) {
            val actual = sha1(part)
            if (actual != sha1) {
                part.delete()
                throw GradleException("SHA-1 mismatch for $url: expected $sha1, got $actual")
            }
        }
        Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)

        return dest
    }

    /**
     * Reads the version JSON of [VERSION] through the manifest.
     *
     * @param cacheDir the cache folder
     * @param sources where to download from
     * @return the parsed version JSON
     */
    private fun versionJson(cacheDir: File, sources: VanillaSources): Map<*, *> {
        val manifest = download(sources.manifestUrl, File(cacheDir, "version_manifest_v2.json"), null)
        val entry = list(map(JsonSlurper().parse(manifest))["versions"]).map { map(it) }.firstOrNull { it["id"] == VERSION }
            ?: throw GradleException("Minecraft $VERSION is not in ${sources.manifestUrl}")
        val file = download(entry["url"] as String, File(cacheDir, "$VERSION.json"), entry["sha1"] as String)

        return map(JsonSlurper().parse(file))
    }

    /**
     * Downloads the asset objects of an index. Entries with the same hash share one object, so each hash makes one
     * task, and no two threads write the same file. An object that is present is kept only if its size matches the
     * index. A copy from [reuseAssets] is checked against the hash and moved into place from a temporary file.
     *
     * @param indexFile the asset index
     * @param assetsDir the assets folder
     * @param assetsBase the address of the asset objects
     * @param reuseAssets a folder with asset objects to reuse, or `null`
     * @return the counts of the objects that were present, copied and downloaded
     * @throws GradleException if a download does not match its hash
     */
    internal fun downloadAssets(indexFile: File, assetsDir: File, assetsBase: String, reuseAssets: File?): AssetCounts {
        val objects = map(map(JsonSlurper().parse(indexFile))["objects"])
        val present = AtomicInteger()
        val copied = AtomicInteger()
        val downloaded = AtomicInteger()
        val pool = Executors.newFixedThreadPool(ASSET_THREADS)
        try {
            val tasks = objects.values.map { map(it) }.distinctBy { it["hash"] as String }.map { entry ->
                val hash = entry["hash"] as String
                val size = (entry["size"] as? Number)?.toLong()
                val relative = "objects/${hash.substring(0, 2)}/$hash"
                Callable {
                    val dest = File(assetsDir, relative)
                    if (dest.isFile && (if (size != null) dest.length() == size else sha1(dest) == hash)) {
                        present.incrementAndGet()
                        return@Callable
                    }

                    dest.delete()
                    val other = reuseAssets?.let { File(it, relative) }
                    if (other != null && other.isFile && sha1(other) == hash) {
                        dest.parentFile.mkdirs()
                        val part = File(dest.path + ".part")
                        Files.copy(other.toPath(), part.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        copied.incrementAndGet()
                    } else {
                        download("$assetsBase/${hash.substring(0, 2)}/$hash", dest, hash)
                        downloaded.incrementAndGet()
                    }
                }
            }
            pool.invokeAll(tasks).forEach { task ->
                try {
                    task.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        } finally {
            pool.shutdownNow()
        }

        return AssetCounts(present.get(), copied.get(), downloaded.get())
    }

    /**
     * Reads a text from an address.
     *
     * @param url the address
     * @return the text
     */
    private fun readText(url: String): String = open(url).getInputStream().use { it.readBytes().decodeToString() }

    /**
     * Opens a connection to an address with the user agent of the check, a connect timeout of 30 s and a read timeout
     * of 60 s, so that a host that stops answering fails the download.
     *
     * @param url the address
     * @return the connection, not yet connected
     */
    internal fun open(url: String): URLConnection {
        val connection = URI(url).toURL().openConnection()
        connection.setRequestProperty("User-Agent", "atlantis-headless")
        connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
        connection.readTimeout = READ_TIMEOUT_MILLIS

        return connection
    }

    /**
     * Casts a parsed JSON value to an object.
     *
     * @param value the value
     * @return the object, or an empty one
     */
    private fun map(value: Any?): Map<*, *> = value as? Map<*, *> ?: emptyMap<Any, Any>()

    /**
     * Casts a parsed JSON value to an array.
     *
     * @param value the value
     * @return the array, or an empty one
     */
    private fun list(value: Any?): List<*> = value as? List<*> ?: emptyList<Any>()
}
