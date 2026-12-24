package de.waterdu.atlantis.util.java.math;

import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.Collection;
import java.util.List;
import java.util.Random;

/**
 * Gets random values from one shared {@link Random}.
 */
public final class RandomUtils {

    private static final Random RANDOM = new Random();

    private RandomUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * @return the shared random number generator
     */
    public static Random getRandom() {
        return RandomUtils.RANDOM;
    }

    /**
     * @return a value from {@code min} to {@code max}, both inclusive. The bounds can be in either order.
     */
    public static byte getBetween(byte min, byte max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }
        return (byte) (RandomUtils.getRandom().nextInt(max - min + 1) + min);
    }

    /**
     * @return a value from {@code min} to {@code max}, both inclusive. The bounds can be in either order.
     */
    public static short getBetween(short min, short max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }
        return (short) (RandomUtils.getRandom().nextInt(max - min + 1) + min);
    }

    /**
     * @return a value from {@code min} to {@code max}, both inclusive. The bounds can be in either order.
     */
    public static int getBetween(int min, int max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }
        return (int) (min + RandomUtils.getRandom().nextLong((long) max - min + 1L));
    }

    /**
     * @return a value from {@code min} to {@code max}, both inclusive. The bounds can be in either order.
     */
    public static long getBetween(long min, long max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }

        var span = max - min + 1L;
        if (span > 0) {
            return RandomUtils.getRandom().nextLong(span) + min;
        }

        var random = RandomUtils.getRandom();
        while (true) {
            var value = random.nextLong();
            if (value >= min && value <= max) {
                return value;
            }
        }
    }

    /**
     * @return a value from the lower bound, inclusive, to the upper bound, exclusive. The bounds can be in either
     *     order.
     */
    public static float getBetween(float min, float max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }
        return RandomUtils.getRandom().nextFloat() * (max - min) + min;
    }

    /**
     * @return a value from the lower bound, inclusive, to the upper bound, exclusive. The bounds can be in either
     *     order.
     */
    public static double getBetween(double min, double max) {
        if (min > max) {
            var temp = min;
            min = max;
            max = temp;
        }
        return RandomUtils.getRandom().nextDouble() * (max - min) + min;
    }

    /**
     * Picks a random element of a collection.
     *
     * @param collection the collection to pick from
     * @param <T> the type of the elements
     * @return a random element of the collection
     * @throws IllegalArgumentException if the collection is empty
     */
    public static <T> T element(Collection<T> collection) {
        if (collection.isEmpty()) {
            throw new IllegalArgumentException("Cannot pick an element of an empty collection");
        }

        var index = RandomUtils.RANDOM.nextInt(collection.size());
        if (collection instanceof List<T> list) {
            return list.get(index);
        }

        var iterator = collection.iterator();
        for (var i = 0; i < index; i++) {
            iterator.next();
        }

        return iterator.next();
    }
}
