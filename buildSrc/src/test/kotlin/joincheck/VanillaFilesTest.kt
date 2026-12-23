package joincheck

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the selection of vanilla libraries and the checks of downloads, without the network.
 */
class VanillaFilesTest {

    @TempDir
    lateinit var dir: File

    private val maven = "https://maven.example.invalid"

    /** Reads the trimmed version JSON of the test resources. */
    private fun version(): Map<*, *> =
        JsonSlurper().parse(File(javaClass.getResource("/joincheck/version-1.21.1.json")!!.toURI())) as Map<*, *>

    /** Lists the names of the libraries that are selected for Linux and an architecture. */
    private fun names(arch: String): List<String> =
        VanillaFiles.selectLibraries(version(), "linux", arch, maven).map { it.name }

    /** Checks that amd64 keeps the Linux natives of Mojang and drops other systems. */
    @Test
    fun amd64SelectsLinuxLibraries() {
        assertEquals(
            listOf("com.mojang:brigadier:1.3.10", "org.lwjgl:lwjgl:3.3.3", "org.lwjgl:lwjgl:3.3.3:natives-linux", "net.example:not-on-osx:1.0"),
            names("amd64"),
        )
        val natives = VanillaFiles.selectLibraries(version(), "linux", "amd64", maven).first { it.name.endsWith("natives-linux") }
        assertEquals("1000000000000000000000000000000000000003", natives.sha1)
    }

    /** Checks that arm64 swaps the LWJGL natives for the Maven Central jar and keeps every other library. */
    @Test
    fun aarch64SubstitutesLwjglNatives() {
        assertEquals(names("amd64"), names("aarch64"))
        val natives = VanillaFiles.selectLibraries(version(), "linux", "aarch64", maven).first { it.name.endsWith("natives-linux") }
        assertEquals("$maven/org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3-natives-linux-arm64.jar", natives.url)
        assertEquals("org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3-natives-linux-arm64.jar", natives.path)
        assertEquals(null, natives.sha1)
        val plain = VanillaFiles.selectLibraries(version(), "linux", "aarch64", maven).first { it.name == "org.lwjgl:lwjgl:3.3.3" }
        assertEquals("https://libraries.example.invalid/org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar", plain.url)
    }

    /** Checks that the architecture rule of a library decides, and that other systems are dropped. */
    @Test
    fun rulesMatchOperatingSystemAndArchitecture() {
        val windowsArm = listOf(mapOf("action" to "allow", "os" to mapOf("name" to "windows", "arch" to "arm64")))
        assertTrue(VanillaFiles.allowed(windowsArm, "windows", "arm64"))
        assertFalse(VanillaFiles.allowed(windowsArm, "windows", "x86"))
        assertFalse(VanillaFiles.allowed(windowsArm, "linux", "arm64"))
        assertTrue(VanillaFiles.allowed(null, "linux", "amd64"))
        assertTrue(VanillaFiles.allowed(emptyList<Any>(), "linux", "amd64"))
        assertFalse(VanillaFiles.allowed(listOf(mapOf("action" to "allow", "features" to mapOf("is_demo_user" to true))), "linux", "amd64"))
    }

    /** Checks that a download with a matching SHA-1 is kept and a second call uses the cache. */
    @Test
    fun downloadKeepsAMatchingFile() {
        val source = File(dir, "source.bin").apply { writeText("content") }
        val dest = File(dir, "out/file.bin")
        val sha1 = VanillaFiles.sha1(source)
        assertEquals(dest, VanillaFiles.download(source.toURI().toString(), dest, sha1))
        assertEquals("content", dest.readText())
        source.delete()
        assertEquals(dest, VanillaFiles.download(source.toURI().toString(), dest, sha1))
    }

    /** Checks that a SHA-1 mismatch throws and leaves no file. */
    @Test
    fun downloadRejectsAMismatch() {
        val source = File(dir, "source.bin").apply { writeText("content") }
        val dest = File(dir, "out/file.bin")
        val error = assertThrows(GradleException::class.java) {
            VanillaFiles.download(source.toURI().toString(), dest, "0000000000000000000000000000000000000000")
        }
        assertTrue(error.message!!.contains("SHA-1 mismatch"))
        assertFalse(dest.exists())
        assertFalse(File(dest.path + ".part").exists())
    }

    /** Checks that a cached file with a wrong SHA-1 is downloaded again. */
    @Test
    fun downloadReplacesAStaleCacheFile() {
        val source = File(dir, "source.bin").apply { writeText("new") }
        val dest = File(dir, "file.bin").apply { writeText("old") }
        VanillaFiles.download(source.toURI().toString(), dest, VanillaFiles.sha1(source))
        assertEquals("new", dest.readText())
    }

    /** Checks the server jar from local metadata, and that a wrong SHA-1 in the version JSON throws. */
    @Test
    fun serverJarFollowsTheMetadataAndChecksSha1() {
        val serverSource = File(dir, "remote/server.jar").apply { parentFile.mkdirs(); writeText("server") }
        val sources = metadata(serverSource, serverSha1 = VanillaFiles.sha1(serverSource))
        val jar = VanillaFiles.serverJar(File(dir, "cache"), sources)
        assertEquals("server", jar.readText())

        val bad = metadata(serverSource, serverSha1 = "0000000000000000000000000000000000000000", name = "bad")
        assertThrows(GradleException::class.java) { VanillaFiles.serverJar(File(dir, "cache-bad"), bad) }
    }

    /** Checks the client launch from local metadata: class path, arguments, options file and a SHA-1 mismatch. */
    @Test
    fun clientLaunchBuildsTheMojangLaunch() {
        val serverSource = File(dir, "remote/server.jar").apply { parentFile.mkdirs(); writeText("server") }
        val sources = metadata(serverSource, serverSha1 = VanillaFiles.sha1(serverSource))
        val gameDir = File(dir, "game")
        val spec = VanillaFiles.clientLaunch(File(dir, "cache"), gameDir, "amd64", sources, null)

        assertEquals("net.minecraft.client.main.Main", spec.mainClass)
        assertEquals(listOf("lib.jar", "client.jar"), spec.classpath.map { it.name })
        assertTrue(spec.classpath.all { it.isFile })
        assertTrue(spec.jvmArgs.contains("-Djava.library.path=${File(dir, "cache/natives-amd64")}"))
        assertEquals(gameDir.absolutePath, spec.args[spec.args.indexOf("--gameDir") + 1])
        assertEquals("17", spec.args[spec.args.indexOf("--assetIndex") + 1])
        val assetHash = VanillaFiles.sha1(File(dir, "remote-ok/asset"))
        assertTrue(File(dir, "cache/assets/objects/${assetHash.substring(0, 2)}/$assetHash").isFile)
        assertTrue(File(gameDir, "options.txt").readText().startsWith("onboardAccessibility:false"))
    }

    /** Checks that a truncated cached asset is downloaded again and the temporary file is gone. */
    @Test
    fun truncatedCachedAssetIsDownloadedAgain() {
        val serverSource = File(dir, "remote/server.jar").apply { parentFile.mkdirs(); writeText("server") }
        val sources = metadata(serverSource, serverSha1 = VanillaFiles.sha1(serverSource))
        val cache = File(dir, "cache")
        VanillaFiles.clientLaunch(cache, File(dir, "game"), "amd64", sources, null)
        val hash = VanillaFiles.sha1(File(dir, "remote-ok/asset"))
        val cached = File(cache, "assets/objects/${hash.substring(0, 2)}/$hash")
        cached.writeText("as")

        VanillaFiles.clientLaunch(cache, File(dir, "game"), "amd64", sources, null)

        assertEquals("asset", cached.readText())
        assertFalse(File(cached.path + ".part").exists())
    }

    /** Checks that an asset object that another folder holds is copied from there, and a wrong copy is downloaded. */
    @Test
    fun assetsAreCopiedFromAReuseFolder() {
        val serverSource = File(dir, "remote/server.jar").apply { parentFile.mkdirs(); writeText("server") }
        val sources = metadata(serverSource, serverSha1 = VanillaFiles.sha1(serverSource))
        val hash = VanillaFiles.sha1(File(dir, "remote-ok/asset"))
        val relative = "objects/${hash.substring(0, 2)}/$hash"
        File(dir, "remote-ok/assets/${hash.substring(0, 2)}/$hash").delete()
        val reuse = File(dir, "loom-assets")
        File(reuse, relative).apply { parentFile.mkdirs(); writeText("asset") }

        VanillaFiles.clientLaunch(File(dir, "cache"), File(dir, "game"), "amd64", sources, reuse)

        val cached = File(dir, "cache/assets/$relative")
        assertEquals("asset", cached.readText())
        assertTrue(File(reuse, relative).isFile, "The reuse folder lost its object")

        cached.delete()
        File(reuse, relative).writeText("wrong")
        assertThrows(Exception::class.java) {
            VanillaFiles.clientLaunch(File(dir, "cache"), File(dir, "game"), "amd64", sources, reuse)
        }
        assertFalse(cached.exists())
    }

    /** Checks that index entries with the same hash make one object, which is downloaded once, and the counts. */
    @Test
    fun entriesWithTheSameHashMakeOneObject() {
        val asset = File(dir, "asset").apply { writeText("asset") }
        val hash = VanillaFiles.sha1(asset)
        val relative = "${hash.substring(0, 2)}/$hash"
        val assetsBase = File(dir, "remote-assets")
        asset.copyTo(File(assetsBase, relative))
        val entry = mapOf("hash" to hash, "size" to 5)
        val index = File(dir, "index.json").apply { writeText(JsonOutput.toJson(mapOf("objects" to mapOf("a/one" to entry, "b/two" to entry)))) }
        val assetsDir = File(dir, "assets")
        val base = assetsBase.toURI().toString().trimEnd('/')

        assertEquals(AssetCounts(0, 0, 1), VanillaFiles.downloadAssets(index, assetsDir, base, null))
        assertEquals("asset", File(assetsDir, "objects/$relative").readText())
        assertFalse(File(assetsDir, "objects/$relative.part").exists())
        assertEquals(AssetCounts(1, 0, 0), VanillaFiles.downloadAssets(index, assetsDir, base, null))

        val reuse = File(dir, "reuse").apply { File(this, "objects/$relative").apply { parentFile.mkdirs(); writeText("asset") } }
        assertEquals(AssetCounts(0, 1, 0), VanillaFiles.downloadAssets(index, File(dir, "assets-copy"), base, reuse))
    }

    /** Checks that an asset with another content than its hash fails with the error of the download itself. */
    @Test
    fun aWrongAssetGivesTheErrorOfTheDownload() {
        val hash = "0000000000000000000000000000000000000000"
        val assetsBase = File(dir, "remote-assets")
        File(assetsBase, "00/$hash").apply { parentFile.mkdirs(); writeText("asset") }
        val index = File(dir, "index.json").apply { writeText(JsonOutput.toJson(mapOf("objects" to mapOf("a" to mapOf("hash" to hash, "size" to 5))))) }

        val error = assertThrows(GradleException::class.java) {
            VanillaFiles.downloadAssets(index, File(dir, "assets"), assetsBase.toURI().toString().trimEnd('/'), null)
        }
        assertTrue(error.message!!.startsWith("SHA-1 mismatch"), error.message)
    }

    /** Checks that a library whose SHA-1 is not in the metadata needs no connection once it is in the cache. */
    @Test
    fun aLibraryWithoutAHashIsCachedWithItsHash() {
        val remote = File(dir, "remote.jar").apply { writeText("natives") }
        val hash = File(dir, "remote.jar.sha1").apply { writeText("${VanillaFiles.sha1(remote)}  remote.jar\n") }
        val library = LibraryFile("org.lwjgl:lwjgl", remote.toURI().toString(), "org/lwjgl/lwjgl.jar", null)
        val cache = File(dir, "cache")

        val file = VanillaFiles.downloadLibrary(library, cache)
        remote.delete()
        hash.delete()

        assertEquals(file, VanillaFiles.downloadLibrary(library, cache))
        assertEquals("natives", file.readText())
    }

    /** Checks that each connection of a download has a connect and a read timeout. */
    @Test
    fun downloadsHaveTimeouts() {
        val connection = VanillaFiles.open(File(dir, "file.bin").apply { writeText("x") }.toURI().toString())

        assertTrue(connection.connectTimeout > 0)
        assertTrue(connection.readTimeout > 0)
    }

    /** Writes local metadata, files and an asset index, and gives the sources that point at them. */
    private fun metadata(server: File, serverSha1: String, name: String = "ok"): VanillaSources {
        val remote = File(dir, "remote-$name").apply { mkdirs() }
        val client = File(remote, "client.jar").apply { writeText("client") }
        val lib = File(remote, "lib.jar").apply { writeText("lib") }
        val asset = File(remote, "asset").apply { writeText("asset") }
        val assetHash = VanillaFiles.sha1(asset)
        val assetsBase = File(remote, "assets")
        File(assetsBase, assetHash.substring(0, 2)).mkdirs()
        asset.copyTo(File(assetsBase, "${assetHash.substring(0, 2)}/$assetHash"))
        val index = File(remote, "17.json").apply {
            writeText(JsonOutput.toJson(mapOf("objects" to mapOf("a/b" to mapOf("hash" to assetHash, "size" to 5)))))
        }
        val version = File(remote, "1.21.1.json").apply {
            writeText(
                JsonOutput.toJson(
                    mapOf(
                        "id" to "1.21.1",
                        "mainClass" to "net.minecraft.client.main.Main",
                        "assetIndex" to mapOf("id" to "17", "sha1" to VanillaFiles.sha1(index), "url" to index.toURI().toString()),
                        "downloads" to mapOf(
                            "client" to mapOf("sha1" to VanillaFiles.sha1(client), "url" to client.toURI().toString()),
                            "server" to mapOf("sha1" to serverSha1, "url" to server.toURI().toString()),
                        ),
                        "libraries" to listOf(
                            mapOf(
                                "name" to "net.example:lib:1.0",
                                "downloads" to mapOf(
                                    "artifact" to mapOf("path" to "net/example/lib/1.0/lib.jar", "sha1" to VanillaFiles.sha1(lib), "url" to lib.toURI().toString()),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        val manifest = File(remote, "manifest.json").apply {
            writeText(
                JsonOutput.toJson(
                    mapOf("versions" to listOf(mapOf("id" to "1.21.1", "url" to version.toURI().toString(), "sha1" to VanillaFiles.sha1(version)))),
                ),
            )
        }
        return VanillaSources(manifest.toURI().toString(), "unused", assetsBase.toURI().toString().trimEnd('/'))
    }
}
