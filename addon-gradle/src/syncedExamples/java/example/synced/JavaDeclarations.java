package example.synced;

import de.waterdu.atlantis.network.Synced;

/**
 * Declares synced values in the ways that Atlantis can read in Java code.
 */
public final class JavaDeclarations {

    public static Synced.PerPlayer<Integer> points;
    public static Synced.Global<String> season;
    private static final String NAME = "constant";

    /**
     * Prevents instantiation.
     */
    private JavaDeclarations() {}

    /**
     * Declares the values.
     *
     * @param start the start value of a value
     */
    public static void declare(int start) {
        points = Synced.perPlayer("points", Integer.class, start > 0 ? start : 0);
        season = Synced.global("season", String.class, "none");
        Synced.global(NAME, int.class, 0);
        Synced.global("path/to.a-value_1", Long.class, 0L);
        Synced.Global.global("nested_class", String.class, "");
        Synced.PerPlayer.perPlayer("nested_class_player", String.class, "");

        var name = "local";
        var copy = name;
        var type = String.class;
        Synced.global(copy, type, "");

        String assigned;
        Synced.global(assigned = "assigned", String.class, assigned);

        Runnable later = () -> Synced.global("in_java_lambda", String.class, "");
        later.run();
    }
}
