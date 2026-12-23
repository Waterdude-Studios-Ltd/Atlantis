package example.synced;

import de.waterdu.atlantis.network.Synced;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Reads synced values as the client code of an addon does, in one nested class for each way.
 */
public final class JavaClient {

    /**
     * Prevents instantiation.
     */
    private JavaClient() {}

    /**
     * Reads with {@code local()}, and calls {@code get} of other types.
     */
    public static final class Local {

        /**
         * @param supplier a supplier that is no synced value
         * @return the values
         */
        public static String read(Supplier<String> supplier) {
            JavaDeclarations.season.onChange(value -> {});
            Supplier<String> season = JavaDeclarations.season::local;
            return supplier.get() + season.get() + JavaDeclarations.points.local();
        }
    }

    /**
     * Reads a global value with {@code get()}.
     */
    public static final class GlobalGet {

        /**
         * @return the value
         */
        public static String read() {
            return JavaDeclarations.season.get();
        }
    }

    /**
     * Reads a per-player value with {@code get(player)}.
     */
    public static final class PlayerGet {

        /**
         * @param player a player
         * @return the value
         */
        public static Integer read(ServerPlayer player) {
            var points = JavaDeclarations.points;
            return points.get(player);
        }
    }

    /**
     * Reads in a lambda.
     */
    public static final class InLambda {

        /**
         * @return a supplier of the value
         */
        public static Supplier<String> read() {
            return () -> JavaDeclarations.season.get();
        }
    }

    /**
     * Reads through a method reference of one value.
     */
    public static final class Reference {

        /**
         * @return a supplier of the value
         */
        public static Supplier<String> read() {
            return JavaDeclarations.season::get;
        }
    }

    /**
     * Reads through a method reference without a value.
     */
    public static final class UnboundReference {

        /**
         * @return a function that reads a value
         */
        public static Function<Synced.Global<String>, String> read() {
            return Synced.Global::get;
        }
    }

    /**
     * Sets a global value.
     */
    public static final class GlobalSet {

        /**
         * Sets the value.
         */
        public static void write() {
            JavaDeclarations.season.set("winter");
        }
    }

    /**
     * Sets a per-player value.
     */
    public static final class PlayerSet {

        /**
         * Sets the value.
         *
         * @param player a player
         */
        public static void write(ServerPlayer player) {
            JavaDeclarations.points.set(player, 1);
        }
    }

    /**
     * Sets through a method reference.
     */
    public static final class SetReference {

        /**
         * @return a consumer that sets the value
         */
        public static Consumer<String> write() {
            return JavaDeclarations.season::set;
        }
    }

    /**
     * Declares a value with a method name that comes through a nested class of {@code Synced}.
     */
    public static final class NestedDeclaration {

        /**
         * Declares the value.
         */
        public static void declare() {
            Synced.Global.global("client", Integer.class, 0);
        }
    }
}
