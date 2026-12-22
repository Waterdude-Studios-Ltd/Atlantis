package de.waterdu.atlantis.addon.gradle.remote

import org.apache.maven.artifact.versioning.ComparableVersion

/**
 * Orders version strings with Maven's [ComparableVersion], as Maven, NeoForge's update checker and Atlantis' own one do,
 * so `1.0.0-beta9` comes before `1.0.0-beta10`, `1.0.0-rc1` before `1.0.0-SNAPSHOT`, and `9.2` and `9.2.0` are equal.
 *
 * Two rules differ from Maven:
 * - Build metadata after `+` is ignored, because it holds the Minecraft version of an artifact.
 * - A version with a `-` qualifier always comes before the same version without one. Maven puts a qualifier that it
 *   does not know, `sp` and a number above the release (`1.0-dev`, `1.0-1`), and takes `ga`, `final`, `release` and `0`
 *   as the release. For Atlantis, each of them is a pre-release (see [isRelease]). So a version with another letter after
 *   its number, such as `5.5.13b`, which Maven puts above `5.5.13`, is above each `5.5.13-…` too.
 */
object VersionOrder : Comparator<String> {

    /**
     * Compares two versions: first the numbers, then whether they have a qualifier, then the qualifiers. See [split].
     *
     * @param a the first version
     * @param b the second version
     * @return a negative number if [a] is lower, `0` if they are equal, a positive number if [a] is higher
     */
    override fun compare(a: String, b: String): Int {
        val (numberA, qualifierA) = split(a.substringBefore('+'))
        val (numberB, qualifierB) = split(b.substringBefore('+'))
        val main = compareWithMaven(numberA, numberB)
        if (main != 0) {
            return main
        }

        return when {
            qualifierA.isEmpty() && qualifierB.isEmpty() -> 0
            qualifierA.isEmpty() -> 1
            qualifierB.isEmpty() -> -1
            else -> compareWithMaven(qualifierA, qualifierB)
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
     * Splits a version into its number and its qualifier. The qualifier starts after the first `-`, or at the first letter
     * if Maven takes the rest as a pre-release, so that `1.0beta1` and `1.0-beta1` are equal, as they are for Maven.
     *
     * @param version the version, without build metadata
     * @return the number and the qualifier, which is empty for a version without one
     */
    private fun split(version: String): Pair<String, String> {
        val number = version.substringBefore('-')
        val digits = number.takeWhile { it.isDigit() || it == '.' }
        if (digits.isNotEmpty() && digits != number && compareWithMaven(number, digits) < 0) {
            return digits to version.substring(digits.length)
        }

        return number to version.substringAfter('-', "")
    }

    /**
     * Compares two strings as Maven versions.
     *
     * @param a the first string
     * @param b the second string
     * @return the comparison result
     */
    private fun compareWithMaven(a: String, b: String): Int = ComparableVersion(a).compareTo(ComparableVersion(b))
}
