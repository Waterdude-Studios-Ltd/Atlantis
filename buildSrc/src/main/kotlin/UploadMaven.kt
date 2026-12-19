import com.jcraft.jsch.ChannelSftp
import de.waterdu.atlantis.addon.gradle.remote.SftpTask
import de.waterdu.atlantis.addon.gradle.remote.VersionOrder
import de.waterdu.atlantis.addon.gradle.remote.mkdirs
import de.waterdu.atlantis.addon.gradle.remote.putAtomic
import de.waterdu.atlantis.addon.gradle.remote.read
import groovy.xml.XmlParser
import groovy.xml.XmlUtil
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Uploads a staged maven repository. The task merges remote `maven-metadata.xml` files with the staged ones, so that
 * existing versions stay listed. Only artifact metadata, which lists versions, marks an artifact; the metadata of a
 * snapshot version is uploaded with its version. Files that the server already has with the same SHA-1 are skipped, so
 * a run that stopped part of the way can run again. The task overwrites released versions whose files differ on the
 * server only with [force]. Each file goes to a temporary name and then replaces the target, and the metadata comes
 * after its checksums. Then, the task regenerates the repository's index page. With [dryRun], the task reads the server
 * but writes nothing.
 */
@DisableCachingByDefault(because = "Uploads to a remote server")
abstract class UploadMaven : SftpTask() {

    @get:InputDirectory
    abstract val staging: DirectoryProperty

    @get:InputFile
    abstract val schema: RegularFileProperty

    @get:Input
    abstract val mavenPath: Property<String>

    @get:Input
    abstract val schemaPath: Property<String>

    @get:Input
    abstract val force: Property<Boolean>

    @get:Input
    abstract val repositoryUrl: Property<String>

    @get:Internal
    abstract val indexOutput: RegularFileProperty

    @TaskAction
    fun upload() {
        val root = staging.get().asFile
        val artifacts = root.walkTopDown()
            .filter { it.name == METADATA && XmlParser().parse(it).isArtifactMetadata() }
            .map { it.parentFile }
            .sorted()
            .toList()
        if (artifacts.isEmpty()) {
            throw GradleException("Nothing staged in $root")
        }

        withSftp { sftp ->
            val uploads = mutableListOf<Pair<File, String>>()
            val conflicts = mutableListOf<String>()
            for (local in artifacts) {
                val relative = local.relativeTo(root).invariantSeparatorsPath
                val remote = "${mavenPath.get().trimEnd('/')}/$relative"
                val staged = XmlParser().parse(local.resolve(METADATA))
                val group = staged.text("groupId")!!
                val artifact = staged.text("artifactId")!!
                val new = staged.versions()
                val existing = sftp.read("$remote/$METADATA")?.let { XmlParser().parseText(it).versions() } ?: emptyList()

                val all = existing + new.filterNot { it in existing }
                writeMetadata(local.resolve(METADATA), group, artifact, all)

                for (version in new) {
                    val files = local.resolve(version).listFiles().orEmpty().filter { it.isFile }.sorted()
                    val changed = files.filterNot { sameAsRemote(sftp, it, "$remote/$version/${it.name}") }
                    if (version in existing && !VersionOrder.isSnapshot(version) && changed.isNotEmpty()) {
                        conflicts += "$group:$artifact:$version"
                    }

                    changed.forEach { uploads += it to "$remote/$version/${it.name}" }
                }

                local.listFiles { file -> file.name.startsWith(METADATA) }.orEmpty()
                    .sortedWith(compareBy<File> { it.name == METADATA }.thenBy { it.name })
                    .forEach { uploads += it to "$remote/${it.name}" }
            }

            if (conflicts.isNotEmpty() && !force.get()) {
                throw GradleException("Already published, bump the version or pass -Pforce:\n  ${conflicts.joinToString("\n  ")}")
            }

            val schemaFile = schema.get().asFile
            uploads += schemaFile to "${schemaPath.get().trimEnd('/')}/${schemaFile.name}"

            for ((file, target) in uploads) {
                if (dryRun.get()) {
                    logger.lifecycle("Would upload ${file.relativeToOrSelf(root)} -> $target")
                    continue
                }

                sftp.mkdirs(target.substringBeforeLast('/'))
                sftp.putAtomic(file.path, target)
                logger.info("Uploaded $target")
            }

            logger.lifecycle("${if (dryRun.get()) "Would upload" else "Uploaded"} ${uploads.size} file(s) for ${artifacts.size} artifact(s) to ${host.get()}")

            val remote = RepositoryView.Sftp(sftp, mavenPath.get())
            val view = if (dryRun.get()) RepositoryView.Overlay(RepositoryView.Local(root), remote) else remote
            MavenIndex.update(sftp, mavenPath.get(), view, repositoryUrl.get(), indexOutput.get().asFile, dryRun.get(), logger)
        }
    }

    /**
     * Writes artifact metadata. `<latest>` is the highest version and `<release>` the highest release, so a hotfix of
     * an older line or a forced publish of an older version does not move them back. Checksum files are written next
     * to it.
     *
     * @param file the metadata file to write
     * @param group the group ID
     * @param artifact the artifact ID
     * @param versions all versions of the artifact, on the server and staged
     */
    private fun writeMetadata(file: File, group: String, artifact: String, versions: List<String>) {
        val latest = VersionOrder.highest(versions) ?: return
        val highestRelease = VersionOrder.highest(versions.filter(VersionOrder::isRelease))
        val release = if (highestRelease == null) "" else "\n    <release>$highestRelease</release>"
        val listed = versions.joinToString("\n") { "      <version>${XmlUtil.escapeXml(it)}</version>" }
        val updated = ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
        file.writeText(
            """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<metadata>
            |  <groupId>$group</groupId>
            |  <artifactId>$artifact</artifactId>
            |  <versioning>
            |    <latest>$latest</latest>$release
            |    <versions>
            |$listed
            |    </versions>
            |    <lastUpdated>$updated</lastUpdated>
            |  </versioning>
            |</metadata>
            |""".trimMargin()
        )
        val bytes = file.readBytes()
        CHECKSUMS.forEach { (extension, algorithm) ->
            file.resolveSibling("${file.name}.$extension").writeText(MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) })
        }
    }

    /**
     * Checks if the server already has the file with the same content, by its `.sha1` file there.
     *
     * @param sftp the SFTP channel
     * @param file the staged file
     * @param target the remote path of the file
     * @return `true` if the remote SHA-1 matches the staged file
     */
    private fun sameAsRemote(sftp: ChannelSftp, file: File, target: String): Boolean {
        if (file.name.endsWith(".sha1") || file.name.endsWith(".md5") || file.name.endsWith(".sha256") || file.name.endsWith(".sha512")) {
            return sftp.read(target)?.trim() == file.readText().trim()
        }

        val remote = sftp.read("$target.sha1")?.trim() ?: return false
        return remote.equals(MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }, ignoreCase = true)
    }

    private companion object {
        const val METADATA = "maven-metadata.xml"
        val CHECKSUMS = mapOf("md5" to "MD5", "sha1" to "SHA-1", "sha256" to "SHA-256", "sha512" to "SHA-512")
    }
}
