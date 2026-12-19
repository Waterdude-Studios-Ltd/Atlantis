package de.waterdu.atlantis.addon.gradle.remote

/**
 * Orders version strings as Maven and NeoForge's update checker do for the versions Atlantis publishes: build metadata
 * after `+` is ignored, the numeric parts before the first `-` are compared as numbers, and a version with a `-`
 * qualifier, such as `1.2.0-beta.1` or `1.2.0-SNAPSHOT`, comes before the same version without one.
 */
object VersionOrder : Comparator<String> {

    /**
     * Compares two versions.
     *
     * @param a the first version
     * @param b the second version
     * @return a negative number if [a] is lower, `0` if they are equal, a positive number if [a] is higher
     */
    override fun compare(a: String, b: String): Int {
        val coreA = a.substringBefore('+')
        val coreB = b.substringBefore('+')
        val main = compareParts(coreA.substringBefore('-'), coreB.substringBefore('-'), '.')
        if (main != 0) {
            return main
        }

        val qualifierA = coreA.substringAfter('-', "")
        val qualifierB = coreB.substringAfter('-', "")
        return when {
            qualifierA.isEmpty() && qualifierB.isEmpty() -> 0
            qualifierA.isEmpty() -> 1
            qualifierB.isEmpty() -> -1
            else -> compareParts(qualifierA, qualifierB, '.', '-')
        }
    }

    /**
     * Tells if a version is a snapshot, that is, if it contains `-SNAPSHOT`, also before build metadata.
     *
     * @param version the version
     * @return `true` for a snapshot
     */
    fun isSnapshot(version: String): Boolean = version.contains("-SNAPSHOT")

    /**
     * Tells if a version is a release, that is, if it has no `-` qualifier.
     *
     * @param version the version
     * @return `true` for a release
     */
    fun isRelease(version: String): Boolean = '-' !in version.substringBefore('+')

    /**
     * Finds the highest version.
     *
     * @param versions the versions
     * @return the highest version, or `null` if there is none
     */
    fun highest(versions: Iterable<String>): String? = versions.maxWithOrNull(this)

    /**
     * Compares two strings part by part. Parts that are both numbers are compared as numbers, other parts as text.
     * A version with more parts is higher when all shared parts are equal.
     *
     * @param a the first string
     * @param b the second string
     * @param separators the characters between parts
     * @return the comparison result
     */
    private fun compareParts(a: String, b: String, vararg separators: Char): Int {
        val partsA = a.split(*separators)
        val partsB = b.split(*separators)
        for (index in 0 until maxOf(partsA.size, partsB.size)) {
            val partA = partsA.getOrNull(index) ?: return -1
            val partB = partsB.getOrNull(index) ?: return 1
            val numberA = partA.toLongOrNull()
            val numberB = partB.toLongOrNull()
            val result = when {
                numberA != null && numberB != null -> numberA.compareTo(numberB)
                numberA != null -> -1
                numberB != null -> 1
                else -> partA.compareTo(partB)
            }
            if (result != 0) {
                return result
            }
        }
        return 0
    }
}
