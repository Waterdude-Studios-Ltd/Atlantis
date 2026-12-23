package example.synced;

import de.waterdu.atlantis.network.Synced;

/**
 * Holds declarations that Atlantis cannot read, one in each nested class.
 */
public final class JavaRefusals {

    /**
     * Prevents instantiation.
     */
    private JavaRefusals() {}

    /**
     * Has a name that is a parameter.
     */
    public static final class NameParameter {

        /**
         * Declares the value.
         *
         * @param name the name of the value
         */
        public static void declare(String name) {
            Synced.perPlayer(name, Integer.class, 0);
        }
    }

    /**
     * Has a name that is one of two constants.
     */
    public static final class TwoNames {

        /**
         * Declares the value.
         *
         * @param first {@code true} for the first name
         */
        public static void declare(boolean first) {
            Synced.global(first ? "first" : "second", Integer.class, 0);
        }
    }

    /**
     * Has a name that is a parameter or a constant.
     */
    public static final class DefaultName {

        /**
         * Declares the value.
         *
         * @param name the name of the value, or {@code null} for the default
         */
        public static void declare(String name) {
            if (name == null) {
                name = "default";
            }
            Synced.global(name, Integer.class, 0);
        }
    }

    /**
     * Has a name that is not valid.
     */
    public static final class InvalidName {

        /**
         * Declares the value.
         */
        public static void declare() {
            Synced.global("Not Valid", Integer.class, 0);
        }
    }

    /**
     * Has a type that is a parameter.
     */
    public static final class TypeParameter {

        /**
         * Declares the value.
         *
         * @param type the type of the value
         */
        public static void declare(Class<Integer> type) {
            Synced.global("typed", type, 0);
        }
    }

    /**
     * Has an array type.
     */
    public static final class ArrayType {

        /**
         * Declares the value.
         */
        public static void declare() {
            Synced.global("array", byte[].class, new byte[0]);
        }
    }

    /**
     * Declares through a method reference.
     */
    public static final class MethodReference {

        /**
         * Declares the value.
         */
        public static void declare() {
            Declaration declaration = Synced::global;
            declaration.declare("reference", Integer.class, 0);
        }
    }

    /**
     * Declares one name with two types.
     */
    public static final class TwoTypes {

        /**
         * Declares the values.
         */
        public static void declare() {
            Synced.global("twice", Integer.class, 0);
            Synced.global("twice", String.class, "");
        }
    }

    /**
     * The shape of {@code Synced.global}.
     */
    public interface Declaration {

        /**
         * Declares a value.
         *
         * @param name the name of the value
         * @param type the type of the value
         * @param defaultValue the default value
         * @return the value
         */
        Synced.Global<Integer> declare(String name, Class<Integer> type, Integer defaultValue);
    }
}
