package de.waterdu.atlantis.addon.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Writes a jar with only `net.fabricmc.api.EnvType` and `net.fabricmc.api.Environment`, copied from the Fabric Loader
 * jar. The addon plugin puts it on the compile class path of the `client` source set, so that `javac` knows the
 * annotation that Loom puts on the client classes of Minecraft, and client code can use no other class of Fabric
 * Loader.
 */
@CacheableTask
abstract class EnvironmentAnnotationsJar : DefaultTask() {

    /**
     * The Fabric Loader jar.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val loader: ConfigurableFileCollection

    /**
     * The jar to write.
     */
    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    /**
     * Copies the two classes into the jar, with the time that Gradle gives the entries of a reproducible archive on each
     * entry, so that the jar is the same at each build and in each time zone.
     *
     * @throws GradleException if the Fabric Loader jar does not have one of the classes
     */
    @TaskAction
    fun write() {
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        val source = loader.singleFile

        ZipFile(source).use { zip ->
            ZipOutputStream(output.outputStream()).use { jar ->
                for (name in CLASSES) {
                    val entry = zip.getEntry(name)
                        ?: throw GradleException("${source.name} has no $name, so the plugin can't give the client source set Fabric Loader's annotations.")
                    jar.putNextEntry(ZipEntry(name).apply { timeLocal = FIXED_TIME })
                    zip.getInputStream(entry).use { it.copyTo(jar) }
                    jar.closeEntry()
                }
            }
        }
    }

    private companion object {
        val CLASSES = listOf("net/fabricmc/api/EnvType.class", "net/fabricmc/api/Environment.class")
        val FIXED_TIME: LocalDateTime = LocalDateTime.of(1980, 2, 1, 0, 0)
    }
}
