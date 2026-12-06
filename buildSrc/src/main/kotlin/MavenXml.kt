import groovy.namespace.QName
import groovy.util.Node

/**
 * Lists the versions of artifact metadata.
 *
 * @return the text of each `version` element
 */
fun Node.versions(): List<String> = elements("version").map { it.text() }

/**
 * Tells if this is the metadata of an artifact, which lists its versions, and not the metadata of one snapshot
 * version.
 *
 * @return `true` if the metadata has a `versions` element
 */
fun Node.isArtifactMetadata(): Boolean = elements("versions").isNotEmpty()

fun Node.elements(name: String): List<Node> = depthFirst().filterIsInstance<Node>().filter { it.localName() == name }

fun Node.text(name: String): String? = children().filterIsInstance<Node>().firstOrNull { it.localName() == name }?.text()

fun Node.localName(): String = when (val name = name()) {
    is QName -> name.localPart
    else -> name.toString()
}
