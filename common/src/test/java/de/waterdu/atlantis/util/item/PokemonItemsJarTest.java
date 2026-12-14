package de.waterdu.atlantis.util.item;

import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks every ID of {@link PokemonItems} against the jars of Pixelmon and Cobblemon that Atlantis builds against. The
 * build gives the paths of the jars in the system properties {@code atlantis.test.pixelmonJar} and
 * {@code atlantis.test.cobblemonJar}. An ID is an item of the mod when the jar has its item lang key in
 * {@code en_us.json} and its item model. When the build cannot get a jar, the property is not set and the check of that
 * mod is skipped with a message, so the report shows it as skipped.
 */
class PokemonItemsJarTest {

    /**
     * Checks that every Pixelmon ID is an item of the Pixelmon jar.
     *
     * @throws IOException if the jar cannot be read
     */
    @Test
    void everyPixelmonIdIsAnItemOfPixelmon() throws IOException {
        PokemonItemsJarTest.check("atlantis.test.pixelmonJar", "pixelmon", PokemonItem::pixelmon);
    }

    /**
     * Checks that every Cobblemon ID is an item of the Cobblemon jar.
     *
     * @throws IOException if the jar cannot be read
     */
    @Test
    void everyCobblemonIdIsAnItemOfCobblemon() throws IOException {
        PokemonItemsJarTest.check("atlantis.test.cobblemonJar", "cobblemon", PokemonItem::cobblemon);
    }

    /**
     * Checks that the check finds IDs that a mod does not have: Cobblemon has no Soul Dew, and Pixelmon names a
     * Christmas Ball in its lang file but has no such item.
     *
     * @throws IOException if a jar cannot be read
     */
    @Test
    void theCheckRefusesIdsThatAModDoesNotHave() throws IOException {
        var pixelmon = System.getProperty("atlantis.test.pixelmonJar");
        var cobblemon = System.getProperty("atlantis.test.cobblemonJar");
        Assumptions.assumeTrue(pixelmon != null && cobblemon != null, "Skipped: the build gave no Pixelmon or no Cobblemon jar");

        assertThat(PokemonItemsJarTest.items(Path.of(pixelmon), "pixelmon")).contains("thunder_stone", "soul_dew").doesNotContain("christmas_ball");
        assertThat(PokemonItemsJarTest.items(Path.of(cobblemon), "cobblemon")).contains("thunder_stone", "ancient_feather_ball").doesNotContain("soul_dew", "feather_ball");
    }

    /**
     * Checks the IDs of one mod against its jar.
     *
     * @param property the system property with the path of the jar
     * @param namespace the namespace of the mod
     * @param id gets the ID of an item in the mod
     * @throws IOException if the jar cannot be read
     */
    private static void check(String property, String namespace, Function<PokemonItem, @Nullable String> id) throws IOException {
        var path = System.getProperty(property);
        Assumptions.assumeTrue(path != null, () -> "Skipped: the build gave no " + namespace + " jar (" + property + " is not set)");

        var jar = Path.of(path);
        assertThat(jar).as("the jar in " + property).exists();

        var items = PokemonItemsJarTest.items(jar, namespace);
        var wrong = new ArrayList<String>();
        var checked = 0;
        for (var item : PokemonItems.all()) {
            var value = id.apply(item);
            if (value == null) {
                continue;
            }

            checked++;
            if (!value.startsWith(namespace + ":") || !items.contains(value.substring(namespace.length() + 1))) {
                wrong.add(value);
            }
        }

        assertThat(checked).as("IDs checked").isPositive();
        assertThat(wrong).as("IDs that are not items of " + jar.getFileName()).isEmpty();
    }

    /**
     * Reads the items of a mod jar: the paths that have both an item lang key and an item model.
     *
     * @param jar the jar
     * @param namespace the namespace of the mod
     * @return the paths of the items
     * @throws IOException if the jar cannot be read
     */
    static Set<String> items(Path jar, String namespace) throws IOException {
        var models = new HashSet<String>();
        var named = new HashSet<String>();
        var modelPrefix = "assets/" + namespace + "/models/item/";
        var langPrefix = "item." + namespace + ".";
        try (var zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var name = entries.nextElement().getName();
                if (name.startsWith(modelPrefix) && name.endsWith(".json") && name.indexOf('/', modelPrefix.length()) < 0) {
                    models.add(name.substring(modelPrefix.length(), name.length() - ".json".length()));
                }
            }

            var lang = zip.getEntry("assets/" + namespace + "/lang/en_us.json");
            assertThat(lang).as("the English lang file of " + jar.getFileName()).isNotNull();
            try (var reader = new InputStreamReader(zip.getInputStream(lang), StandardCharsets.UTF_8)) {
                for (var key : JsonParser.parseReader(reader).getAsJsonObject().keySet()) {
                    if (key.startsWith(langPrefix) && key.indexOf('.', langPrefix.length()) < 0) {
                        named.add(key.substring(langPrefix.length()));
                    }
                }
            }
        }

        models.retainAll(named);
        return models;
    }
}
