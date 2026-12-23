package de.waterdu.atlantis.mod.version;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.apache.maven.artifact.versioning.ComparableVersion;

/**
 * Orders the versions of update files, with the rules of the {@code VersionOrder} of the build plugin, which writes the
 * files. Keep the two the same.
 * <p>
 * It compares as Maven's {@link ComparableVersion}, with two other rules. Build metadata after {@code +} is ignored. A
 * version with a {@code -} qualifier always comes before the same version without one: Maven puts a qualifier that it
 * does not know, such as in {@code 1.0-dev}, above the release.
 */
final class VersionOrder {

    private VersionOrder() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Compares two versions: first the numbers, then whether they have a qualifier, then the qualifiers.
     *
     * @param a the first version
     * @param b the second version
     * @return a negative number if the first version is lower, {@code 0} if they are equal, or a positive number if it
     *     is higher
     */
    static int compare(String a, String b) {
        var first = VersionOrder.split(a);
        var second = VersionOrder.split(b);
        var main = VersionOrder.compareWithMaven(first.number(), second.number());
        if (main != 0) {
            return main;
        }

        if (first.qualifier().isEmpty() || second.qualifier().isEmpty()) {
            return Boolean.compare(first.qualifier().isEmpty(), second.qualifier().isEmpty());
        }

        return VersionOrder.compareWithMaven(first.qualifier(), second.qualifier());
    }

    /**
     * Splits a version into its number and its qualifier, without its build metadata. The qualifier starts after the
     * first {@code -}, or at the first letter if Maven takes the rest as a pre-release, so that {@code 1.0beta1} and
     * {@code 1.0-beta1} are equal.
     *
     * @param version the version
     * @return the two parts
     */
    private static Parts split(String version) {
        var plus = version.indexOf('+');
        var plain = plus < 0 ? version : version.substring(0, plus);
        var dash = plain.indexOf('-');
        var number = dash < 0 ? plain : plain.substring(0, dash);

        var length = 0;
        while (length < number.length() && (Character.isDigit(number.charAt(length)) || number.charAt(length) == '.')) {
            length++;
        }

        var digits = number.substring(0, length);
        if (length > 0 && length < number.length() && VersionOrder.compareWithMaven(number, digits) < 0) {
            return new Parts(digits, plain.substring(length));
        }

        return new Parts(number, dash < 0 ? "" : plain.substring(dash + 1));
    }

    /**
     * Compares two texts as Maven versions.
     *
     * @param a the first text
     * @param b the second text
     * @return the comparison result
     */
    private static int compareWithMaven(String a, String b) {
        return new ComparableVersion(a).compareTo(new ComparableVersion(b));
    }

    /**
     * The parts of a version that decide its order.
     *
     * @param number the part before the qualifier
     * @param qualifier the qualifier, or an empty string if the version has none
     */
    private record Parts(String number, String qualifier) {}
}
