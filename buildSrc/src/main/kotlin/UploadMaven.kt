import com.jcraft.jsch.ChannelSftp
import de.waterdu.atlantis.addon.gradle.remote.RemoteFiles
import de.waterdu.atlantis.addon.gradle.remote.SftpTask
import de.waterdu.atlantis.addon.gradle.remote.VersionOrder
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
 *
 * Before the task reads a folder, it restores the files whose upload was interrupted, and stops if that fails, see
 * [RemoteFiles]. Metadata that is missing next to version folders is made again from these folders.
 *
 * The addon schema has one public copy for all versions, so only a publish of the highest release replaces it, or any
 * publish with [force] or while there is no release. Each publish also uploads the schema of its own version, see
 * [versionSchema], before the first metadata that lists the version. It follows the rules of the version's artifacts: an
 * identical one is skipped, and another one for a published version that is not a snapshot needs [force].
 */
@DisableCachingByDefault(because = "Uploads to a remote server")
abstract class UploadMaven : SftpTask() {

    @get:InputDirectory
    abstract val staging: DirectoryProperty

    @get:InputFile
    abstract val schema: RegularFileProperty

    /**
     * The version of Atlantis, for the name of the schema of this version.
     */
    @get:Input
    abstract val version: Property<String>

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

    /**
     * Uploads the staged artifacts and updates the index page.
     */
    @TaskAction
    fun upload() {
        stagedArtifacts()
        withSftp { sftp -> upload(sftp) }
    }

    /**
     * Uploads the staged artifacts and updates the index page over a connected channel.
     *
     * @param sftp the connected channel
     */
    internal fun upload(sftp: ChannelSftp) {
        val root = staging.get().asFile
        val artifacts = stagedArtifacts()
        val server = RemoteFiles(sftp, dryRun.get(), logger)
        val uploads = mutableListOf<ArtifactUpload>()
        val conflicts = mutableListOf<String>()
        var highestRelease = true
        for (local in artifacts) {
            val relative = local.relativeTo(root).invariantSeparatorsPath
            val remote = "${mavenPath.get().trimEnd('/')}/$relative"
            val staged = XmlParser().parse(local.resolve(METADATA))
            val group = staged.text("groupId")!!
            val artifact = staged.text("artifactId")!!
            val new = staged.versions()
            val metadata = server.read("$remote/$METADATA")
            val existing = metadata?.let { XmlParser().parseText(it).versions() } ?: versionFolders(server, remote)
            if (metadata == null && existing.isNotEmpty()) {
                logger.warn("$remote has no $METADATA. It is made again from the version folders: ${existing.joinToString()}")
            }

            val all = existing + new.filterNot { it in existing }
            writeMetadata(local.resolve(METADATA), group, artifact, all)
            highestRelease = highestRelease && hasHighestRelease(new, all)

            val files = mutableListOf<Pair<File, String>>()
            for (version in new) {
                val stagedFiles = local.resolve(version).listFiles().orEmpty().filter { it.isFile }.sorted()
                val changed = stagedFiles.associateWith { compareWithRemote(server, it, "$remote/$version/${it.name}") }.filterValues { it != RemoteState.SAME }
                val published = if (metadata == null) RemoteState.DIFFERENT in changed.values else changed.isNotEmpty()
                if (version in existing && !VersionOrder.isSnapshot(version) && published) {
                    conflicts += "$group:$artifact:$version"
                }

                changed.keys.forEach { files += it to "$remote/$version/${it.name}" }
            }
            uploads += ArtifactUpload(local, remote, group, artifact, new, existing, all, metadata, files)
        }

        val schemaFolder = schemaPath.get().trimEnd('/')
        val versionSchema = versionSchema()
        val versionSchemaTarget = "$schemaFolder/${versionSchema.name}"
        val publishedSchema = server.read(versionSchemaTarget)
        if (publishedSchema != versionSchema.readText()) {
            val published = uploads.any { upload -> upload.existing.any { it.substringBefore('+') == version.get().substringBefore('+') } }
            if (publishedSchema != null && published && !VersionOrder.isSnapshot(version.get())) {
                conflicts += versionSchema.name
            }

            uploads.first().files += versionSchema to versionSchemaTarget
        }

        if (conflicts.isNotEmpty() && !force.get()) {
            throw GradleException("Already published, bump the version or pass -Pforce:\n  ${conflicts.joinToString("\n  ")}")
        }

        val schemaFile = schema.get().asFile
        val schemaTarget = "$schemaFolder/${schemaFile.name}"
        val schemaUpload = if (highestRelease || force.get()) listOf(schemaFile to schemaTarget) else emptyList()
        if (schemaUpload.isEmpty()) {
            logger.lifecycle("$schemaTarget stays as it is, because this is not the highest release. Pass -Pforce to replace it.")
        }

        var count = 0
        for (upload in uploads) {
            if (!dryRun.get() && upload.files.isNotEmpty()) {
                mergeAgain(server, upload)
            }

            count += put(server, root, upload.files)
            if (!dryRun.get()) {
                mergeAgain(server, upload)
            }

            count += put(server, root, upload.metadataFiles())
        }
        count += put(server, root, schemaUpload)
        logger.lifecycle("${if (dryRun.get()) "Would upload" else "Uploaded"} $count file(s) for ${artifacts.size} artifact(s) to ${host.get()}")

        val remote = RepositoryView.Sftp(server, mavenPath.get())
        val view = if (dryRun.get()) RepositoryView.Overlay(RepositoryView.Local(root), remote) else remote
        MavenIndex.update(server, mavenPath.get(), view, repositoryUrl.get(), indexOutput.get().asFile, dryRun.get(), logger)
    }

    /**
     * Writes the schema of this version, `addon-<version>.schema.json` without build metadata in the version, to the
     * temporary folder of the task. If the schema has an `$id`, it names the URL of this file.
     *
     * @return the file
     */
    private fun versionSchema(): File {
        val source = schema.get().asFile
        val name = "${source.name.substringBefore('.')}-${version.get().substringBefore('+')}.${source.name.substringAfter('.')}"
        val id = Regex("(\"\\\$id\"\\s*:\\s*\"[^\"]*/)${Regex.escape(source.name)}\"")
        return temporaryDir.resolve(name).apply { writeText(id.replaceFirst(source.readText(), "$1$name\"")) }
    }

    /**
     * Uploads files, or logs them in a dry run.
     *
     * @param server the files of the server
     * @param root the folder of the staged repository
     * @param files the local files with their remote paths, in order
     * @return the number of files
     */
    private fun put(server: RemoteFiles, root: File, files: List<Pair<File, String>>): Int {
        for ((file, target) in files) {
            if (dryRun.get()) {
                logger.lifecycle("Would upload ${file.relativeToOrSelf(root)} -> $target")
                continue
            }

            server.put(file, target)
            logger.info("Uploaded $target")
        }

        return files.size
    }

    /**
     * Reads the metadata of an artifact again, and adds the versions that another publisher added since. This runs before
     * the first file of the artifact, so that a publish of the same version stops before it replaces a file, and right
     * before the metadata is replaced, because the upload of the files takes long. The server has no lock, so two
     * publishers that write to one artifact within the same few seconds can still lose a version or mix their files.
     *
     * @param server the files of the server
     * @param upload the artifact
     * @throws GradleException if another publisher replaces the metadata now, or added the same version
     */
    private fun mergeAgain(server: RemoteFiles, upload: ArtifactUpload) {
        val current = server.read("${upload.remote}/$METADATA")
        if (current == upload.metadata) {
            return
        }

        if (current == null) {
            throw GradleException("${upload.remote}/$METADATA is gone, because another publish replaces it at the same time. Run the task again.")
        }

        val versions = XmlParser().parseText(current).versions()
        val taken = upload.new.filter { it in versions && it !in upload.existing && !VersionOrder.isSnapshot(it) }
        if (taken.isNotEmpty() && !force.get()) {
            throw GradleException("Another publish added ${taken.joinToString()} of ${upload.group}:${upload.artifact} at the same time. Check its files, then run the task again.")
        }

        writeMetadata(upload.local.resolve(METADATA), upload.group, upload.artifact, versions + upload.all.filterNot { it in versions })
    }

    /**
     * Finds the folders of the staged artifacts.
     *
     * @return the folders, sorted
     * @throws GradleException if nothing is staged
     */
    private fun stagedArtifacts(): List<File> {
        val root = staging.get().asFile
        val artifacts = root.walkTopDown()
            .filter { it.name == METADATA && XmlParser().parse(it).isArtifactMetadata() }
            .map { it.parentFile }
            .sorted()
            .toList()
        if (artifacts.isEmpty()) {
            throw GradleException("Nothing staged in $root")
        }

        return artifacts
    }

    /**
     * Finds the versions of an artifact by its folders on the server. A folder without a POM is not a version, because
     * its upload did not end.
     *
     * @param server the files of the server
     * @param artifact the remote path of the artifact
     * @return the versions, lowest first
     */
    private fun versionFolders(server: RemoteFiles, artifact: String): List<String> = server.list(artifact)
        .filter { folder -> folder.directory && server.list("$artifact/${folder.name}").any { !it.directory && it.name.endsWith(".pom") } }
        .map { it.name }
        .sortedWith(VersionOrder)

    /**
     * Tells if the highest release of an artifact is one of the staged versions.
     *
     * @param new the staged versions
     * @param all all versions of the artifact, on the server and staged
     * @return `true` if it is, or if the artifact has no release
     */
    private fun hasHighestRelease(new: List<String>, all: List<String>): Boolean {
        val highest = VersionOrder.highest(all.filter(VersionOrder::isRelease)) ?: return true
        return new.any { VersionOrder.isRelease(it) && VersionOrder.compare(it, highest) == 0 }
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
     * Compares a staged file with the one on the server, by the `.sha1` file there.
     *
     * @param server the files of the server
     * @param file the staged file
     * @param target the remote path of the file
     * @return the state of the remote file. A file without a `.sha1` file counts as missing, because its upload did not
     *     end.
     */
    private fun compareWithRemote(server: RemoteFiles, file: File, target: String): RemoteState {
        val checksum = CHECKSUMS.keys.any { file.name.endsWith(".$it") }
        val remote = server.read(if (checksum) target else "$target.sha1")?.trim() ?: return RemoteState.MISSING
        val local = if (checksum) file.readText().trim() else MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        return if (remote.equals(local, ignoreCase = true)) RemoteState.SAME else RemoteState.DIFFERENT
    }

    /**
     * A staged artifact and what to upload of it.
     *
     * @property local the staged folder
     * @property remote the remote path of the artifact
     * @property group the group ID
     * @property artifact the artifact ID
     * @property new the staged versions
     * @property existing the versions on the server
     * @property all the versions of both
     * @property metadata the metadata on the server when the task started, or `null` if there was none
     * @property files the changed files to upload before the metadata, with their remote paths
     */
    private class ArtifactUpload(
        val local: File,
        val remote: String,
        val group: String,
        val artifact: String,
        val new: List<String>,
        val existing: List<String>,
        val all: List<String>,
        val metadata: String?,
        val files: MutableList<Pair<File, String>>
    ) {

        /**
         * Gives the metadata files, checksums first, so that clients never see new metadata with old checksums for long.
         *
         * @return the files with their remote paths
         */
        fun metadataFiles(): List<Pair<File, String>> = local.listFiles { file -> file.name.startsWith(METADATA) }.orEmpty()
            .sortedWith(compareBy<File> { it.name == METADATA }.thenBy { it.name })
            .map { it to "$remote/${it.name}" }
    }

    /**
     * What the server has for a staged file.
     */
    private enum class RemoteState {
        SAME,
        DIFFERENT,
        MISSING
    }

    private companion object {
        const val METADATA = "maven-metadata.xml"
        val CHECKSUMS = mapOf("md5" to "MD5", "sha1" to "SHA-1", "sha256" to "SHA-256", "sha512" to "SHA-512")
    }
}
