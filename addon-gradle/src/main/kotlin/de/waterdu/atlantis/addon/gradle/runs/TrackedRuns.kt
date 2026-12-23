package de.waterdu.atlantis.addon.gradle.runs

import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The run configurations that the addon plugin and Loom wrote for the runs of the cells, each with a hash of its
 * content after the plugin last wrote it. [GenerateAddonIdeaRuns] keeps them in a file, so that it deletes only its own
 * run configurations, and only those that the author did not change.
 *
 * The hash is of the XML in a normal form: the elements, their attributes in the order of their names, and the text
 * without the space around it. At each sync, Loom reads a run configuration that it wrote and writes it again in its
 * own form, with other attribute orders and spaces, so a hash of the bytes would see a change that the author did not
 * make. A file that is not XML gets the hash of its bytes. A record of the bytes, as an earlier plugin wrote it, still
 * matches.
 *
 * A run configuration that Loom writes later in the same sync is first recorded as expected, without a hash, and gets
 * its hash after Loom wrote it ([recordExpected]).
 *
 * @param file the file of the record
 * @param hashes the hash of each run configuration, or [EXPECTED], by its file name
 */
class TrackedRuns private constructor(private val file: File, private val hashes: MutableMap<String, String>) {

    /**
     * Whether a run configuration is recorded and has the content that the plugin last wrote.
     *
     * @param run the run configuration
     * @return `true` if the hash of the file is the recorded hash
     */
    fun isUnchanged(run: File): Boolean = hashes[run.name]?.let { matches(run, it) } ?: false

    /**
     * Records a run configuration that the plugin wrote, with the hash of its content.
     *
     * @param run the run configuration
     */
    fun record(run: File) {
        hashes[run.name] = hash(run)
    }

    /**
     * Records the name of a run configuration that Loom writes later in the sync.
     *
     * @param name the file name of the run configuration
     */
    fun expect(name: String) {
        hashes[name] = EXPECTED
    }

    /**
     * Gives each run configuration that Loom wrote since [expect] its hash, and forgets those that Loom did not write.
     *
     * @param folder the `.idea/runConfigurations` folder
     */
    fun recordExpected(folder: File) {
        hashes.filterValues { it == EXPECTED }.keys.forEach { name ->
            val run = GenerateAddonIdeaRuns.exactFile(folder, name)
            if (run == null) {
                hashes.remove(name)
            } else {
                hashes[name] = hash(run)
            }
        }
    }

    /**
     * Deletes the recorded run configurations that are no longer expected, if they did not change, and forgets them.
     * It also forgets an expected run configuration that is missing or that changed, so that it never deletes it.
     *
     * @param folder the `.idea/runConfigurations` folder
     * @param expected the file names of the run configurations of the selected cells
     * @return each run configuration that is no longer expected and exists, with what happened to it
     */
    fun removeStale(folder: File, expected: Set<String>): List<Pair<File, StaleRun>> {
        val stale = mutableListOf<Pair<File, StaleRun>>()
        hashes.toMap().forEach { (name, recorded) ->
            val run = GenerateAddonIdeaRuns.exactFile(folder, name)
            val unchanged = run != null && matches(run, recorded)
            if (name in expected) {
                if (!unchanged) {
                    hashes.remove(name)
                }
            } else {
                hashes.remove(name)
                if (run != null) {
                    if (unchanged) {
                        run.delete()
                    }

                    stale += run to when {
                        unchanged -> StaleRun.DELETED
                        recorded == EXPECTED -> StaleRun.KEPT_UNKNOWN
                        else -> StaleRun.KEPT_CHANGED
                    }
                }
            }
        }

        return stale
    }

    /**
     * Writes the record to its file, one `name=hash` line per run configuration, in the order of the names.
     */
    fun write() {
        file.parentFile.mkdirs()
        file.writeText(hashes.toSortedMap().entries.joinToString("") { (name, hash) -> "$name=$hash\n" })
    }

    /**
     * Whether a run configuration has a recorded hash, in the normal form or of its bytes.
     *
     * @param run the run configuration
     * @param recorded the recorded hash, or [EXPECTED]
     * @return `true` if the file exists and has the recorded hash
     */
    private fun matches(run: File, recorded: String): Boolean =
        recorded != EXPECTED && run.isFile && (recorded == hash(run) || recorded == bytesHash(run.readBytes()))

    /**
     * What [removeStale] did with a run configuration that is no longer expected.
     */
    enum class StaleRun {

        /**
         * It was deleted, because it did not change.
         */
        DELETED,

        /**
         * It stays, because it changed.
         */
        KEPT_CHANGED,

        /**
         * It stays, because the sync that wrote it ended before the plugin recorded its content, so nothing tells if it
         * changed.
         */
        KEPT_UNKNOWN
    }

    companion object {

        /**
         * The value of a run configuration that Loom writes later in the sync.
         */
        private const val EXPECTED = "expected"

        /**
         * Reads the record of a file.
         *
         * @param file the file of the record, which may not exist yet
         * @return the record, empty if the file does not exist
         */
        fun read(file: File): TrackedRuns {
            val properties = Properties()
            if (file.isFile) {
                file.reader().use(properties::load)
            }

            return TrackedRuns(file, properties.stringPropertyNames().associateWith(properties::getProperty).toMutableMap())
        }

        /**
         * Gives the SHA-256 hash of the normal form of a run configuration, or of its bytes if it is not XML.
         *
         * @param file the run configuration
         * @return the hash, as hexadecimal digits
         */
        internal fun hash(file: File): String {
            val bytes = file.readBytes()
            val normal = runCatching { normalForm(bytes) }.getOrNull() ?: return bytesHash(bytes)
            return bytesHash(normal.toByteArray())
        }

        /**
         * Gives the SHA-256 hash of bytes.
         *
         * @param bytes the bytes
         * @return the hash, as hexadecimal digits
         */
        private fun bytesHash(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        /**
         * Gives the normal form of an XML document: each element with its attributes in the order of their names, and
         * each text without the space around it. Comments, processing instructions and the space between elements are
         * left out.
         *
         * @param bytes the document
         * @return the normal form
         * @throws Exception if the bytes are not an XML document
         */
        private fun normalForm(bytes: ByteArray): String {
            val factory = DocumentBuilderFactory.newInstance()
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.isExpandEntityReferences = false
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(SilentErrors)
            val document = builder.parse(ByteArrayInputStream(bytes))
            return StringBuilder().also { append(document.documentElement, it) }.toString()
        }

        /**
         * Fails on the errors of the XML parser without a message on the console, because a file that is not XML only
         * gets the hash of its bytes.
         */
        private object SilentErrors : ErrorHandler {

            /**
             * Ignores a warning.
             *
             * @param exception the warning
             */
            override fun warning(exception: SAXParseException) = Unit

            /**
             * Fails on an error.
             *
             * @param exception the error
             * @throws SAXParseException always
             */
            override fun error(exception: SAXParseException) = throw exception

            /**
             * Fails on a fatal error.
             *
             * @param exception the error
             * @throws SAXParseException always
             */
            override fun fatalError(exception: SAXParseException) = throw exception
        }

        /**
         * Adds the normal form of a node and its children.
         *
         * @param node the node
         * @param out the normal form so far
         */
        private fun append(node: Node, out: StringBuilder) {
            when (node.nodeType) {
                Node.ELEMENT_NODE -> {
                    out.append('<').append(node.nodeName)
                    val attributes = node.attributes
                    (0 until attributes.length).map(attributes::item).sortedBy { it.nodeName }.forEach { attribute ->
                        out.append(' ').append(attribute.nodeName).append("=\"").append(attribute.nodeValue.replace("\"", "&quot;")).append('"')
                    }
                    out.append('>')
                    val children = node.childNodes
                    (0 until children.length).forEach { append(children.item(it), out) }
                    out.append("</").append(node.nodeName).append('>')
                }
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> node.nodeValue.trim().takeIf { it.isNotEmpty() }?.let { out.append(it.replace("<", "&lt;")) }
            }
        }
    }
}
