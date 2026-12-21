import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader

/**
 * Checks that a dedicated server can never load a class of `de.waterdu.atlantis.client` through the classes of a loader
 * module. Only the classes of that package and the client mixins of the mixin configs may name a type of it, in a
 * descriptor, a signature, an annotation or an instruction. The main classes of a loader module also hold the classes
 * of common, which each loader compiles again.
 */
abstract class CheckClientIsolation : DefaultTask() {

    /**
     * The class folders of the `main` source set of the loader module.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: ConfigurableFileCollection

    /**
     * The mixin configs of the loader module, which list the client mixins.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val mixinConfigs: ConfigurableFileCollection

    /**
     * The file that the task writes when the check passes, so that Gradle can skip an unchanged check.
     */
    @get:OutputFile
    abstract val marker: RegularFileProperty

    /**
     * Scans the classes.
     *
     * @throws GradleException if a class outside the client package and the client mixins names a type of the client
     *     package
     */
    @TaskAction
    fun check() {
        val allowed = mixinConfigs.files.flatMap { ClientIsolation.clientMixins(it.readText()) }.toSet()
        val classFiles = linkedMapOf<String, ByteArray>()
        classes.asFileTree.matching { include("**/*.class") }.visit {
            if (!isDirectory) {
                classFiles[relativePath.pathString.removeSuffix(".class")] = file.readBytes()
            }
        }

        val offenders = ClientIsolation.offenders(classFiles, allowed)
        if (offenders.isNotEmpty()) {
            throw GradleException("A dedicated server never loads de.waterdu.atlantis.client, but these classes name it:\n" + offenders.joinToString("\n"))
        }

        marker.get().asFile.apply { parentFile.mkdirs() }.writeText("${classFiles.size} classes checked\n")
    }
}

/**
 * The rules of [CheckClientIsolation], apart from Gradle, so that tests can call them.
 */
object ClientIsolation {

    /**
     * The internal name prefix of the client package of Atlantis.
     */
    const val CLIENT_PACKAGE = "de/waterdu/atlantis/client/"

    private const val UTF8_TAG = 1

    /**
     * Reads the client mixins of a mixin config.
     *
     * @param json the text of the mixin config
     * @return the internal names of the classes of its `client` list
     */
    fun clientMixins(json: String): Set<String> {
        val config = JsonSlurper().parseText(json) as? Map<*, *> ?: return emptySet()
        val prefix = (config["package"] as? String)?.replace('.', '/')?.let { "$it/" } ?: return emptySet()

        return (config["client"] as? List<*>).orEmpty().filterIsInstance<String>().map { prefix + it.replace('.', '/') }.toSet()
    }

    /**
     * Finds the classes that may not name the client package but do.
     *
     * @param classes the class files, by the internal name of their class
     * @param clientMixins the internal names of the client mixins
     * @return a line for each such class and each text that names the package, sorted
     */
    fun offenders(classes: Map<String, ByteArray>, clientMixins: Set<String>): List<String> {
        val lines = sortedSetOf<String>()
        for ((name, bytes) in classes) {
            if (name.startsWith(CLIENT_PACKAGE) || name.substringBefore('$') in clientMixins) {
                continue
            }

            references(bytes).forEach { lines += "$name -> $it" }
        }

        return lines.toList()
    }

    /**
     * Collects the UTF-8 texts of the constant pool of a class that name the client package. Each type that a class
     * names is in such a text.
     *
     * @param bytes the class file
     * @return the texts
     */
    private fun references(bytes: ByteArray): Set<String> {
        val reader = ClassReader(bytes)
        val texts = mutableSetOf<String>()
        for (index in 1 until reader.itemCount) {
            val offset = reader.getItem(index)
            if (offset <= 0 || bytes[offset - 1].toInt() != UTF8_TAG) {
                continue
            }

            val text = String(bytes, offset + 2, reader.readUnsignedShort(offset), Charsets.ISO_8859_1)
            if (CLIENT_PACKAGE in text) {
                texts += text
            }
        }

        return texts
    }
}
