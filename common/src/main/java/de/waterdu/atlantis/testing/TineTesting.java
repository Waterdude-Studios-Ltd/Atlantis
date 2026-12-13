package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.ModExtension;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Navigation;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.editor.SettingsPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets the unit tests of a Tine build its pages and run its code without a server. Call {@link #bootstrap()} first, for
 * example in a {@code @BeforeAll} method. It starts the registries of Minecraft and gives Atlantis a mod loader without
 * a server:
 *
 * <ul>
 *     <li>{@code ServerUtils.server()} gives {@code null}, and the registries of the server are
 *     {@code RegistryAccess.EMPTY}. {@code ConfigurableItemStack.stack()} gives the item of an item ID, without the
 *     components that need the registries of a server.</li>
 *     <li>{@code CONFIG.orElse(...)} and {@code de.waterdu.atlantis.Settings.get()} give their defaults, and the
 *     config directory is a new temporary directory.</li>
 *     <li>Permission checks of the players of {@link #player(String...)} and {@link #operator(String...)} give the
 *     nodes of that player, so a page with gates builds.</li>
 *     <li>{@code Mods.pokemon()} throws until the test calls {@link #pokemon()}.</li>
 * </ul>
 *
 * <pre>{@code
 * @BeforeAll
 * static void bootstrap() {
 *     TineTesting.bootstrap();
 * }
 *
 * @Test
 * void theStartPageShowsEachPart() {
 *     assertEquals(5, TineTesting.buttons(new StartUI(), TineTesting.operator()).size());
 *     assertEquals(2, TineTesting.buttons(new StartUI(), TineTesting.player()).size());
 * }
 *
 * @Test
 * void theBattlePageOffersTheAIsOfTheMod() {
 *     TineTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
 *     TineTesting.buttons(new BattleUI(data, null), TineTesting.operator());
 * }
 * }</pre>
 *
 * <p>The tests run without the mixins of Atlantis, so the methods that Atlantis adds to Minecraft classes, such as
 * {@code player.audience()}, do not exist there. A test that needs a player object, a level or a battle belongs in a
 * test on a server.
 */
public final class TineTesting {

    private static final String POKEMON_ID = "atlantis_test_pokemon";
    private static final Map<UUID, TestPlayer> PLAYERS = new ConcurrentHashMap<>();
    private static final TestPokemon POKEMON = new TestPokemon();
    private static volatile @Nullable TestLoader loader;
    private static volatile boolean minecraft;

    private TineTesting() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts the registries of Minecraft once, and gives Atlantis the mod loader of the tests if no mod loader is
     * active. A second call does nothing.
     */
    public static synchronized void bootstrap() {
        if (!minecraft) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            minecraft = true;
        }

        if (!Mods.isDelegatePresent(ModLoaderDelegate.class)) {
            TineTesting.activate(TineTesting.loader());
        }
    }

    /**
     * Makes a test player without an operator level. The player has the given nodes, and the nodes whose default is
     * {@link PermissionDefault#ALL}.
     *
     * @param nodes the permission nodes of the player
     * @return the player, who is not online
     */
    public static PlayerReference player(String... nodes) {
        return TineTesting.player(0, nodes);
    }

    /**
     * Makes a test player with operator level 4. The player has the given nodes, and each node whose default is not
     * {@link PermissionDefault#NONE}.
     *
     * @param nodes the permission nodes of the player, such as nodes whose default is {@link PermissionDefault#NONE}
     * @return the player, who is not online
     */
    public static PlayerReference operator(String... nodes) {
        return TineTesting.player(PermissionDefault.OWNER.level(), nodes);
    }

    /**
     * Builds the buttons of a page for a player, as the page does when it opens.
     *
     * @param page the page
     * @param player the player who views the page, such as a player of {@link #operator(String...)}
     * @return the buttons, in the order that the page adds them
     */
    public static List<Button> buttons(Page page, PlayerReference player) {
        TineTesting.bootstrap();
        List<Button> buttons = new ArrayList<>();
        page.addButtons(player, ButtonCollector.of(buttons::add));
        return buttons;
    }

    /**
     * Finds the navigation buttons ({@link Button#isNavigation()}) that a page puts in its chest rows, which hold only
     * content. A test of a page that hides the inventory checks that the list is empty:
     *
     * <pre>{@code
     * assertThat(TineTesting.navigationInChest(new GymsUI(...), TineTesting.player())).isEmpty();
     * }</pre>
     *
     * A page that shows the inventory has its navigation bar in its last chest row, so the list holds those buttons.
     *
     * @param page the page
     * @param player the player who views the page
     * @return the navigation buttons at an index below {@link Navigation#chestSlots()}, in the order that the page adds
     *     them
     */
    public static List<Button> navigationInChest(Page page, PlayerReference player) {
        var navigation = page.options(player).navigation();
        return TineTesting.buttons(page, player).stream()
                .filter(button -> button.isNavigation() && navigation.isInChest(button.index()))
                .toList();
    }

    /**
     * Counts the settings that a settings page and each page of its groups show to a player, so that a test can keep
     * each page at about a dozen settings. A setting that the player may not use counts, as its barrier shows. A group
     * that shows one setting in its place counts as that setting, and has no page.
     *
     * <pre>{@code
     * var counts = TineTesting.fieldCounts(new GymDataUI(data, null), TineTesting.operator());
     * assertThat(counts).allSatisfy((page, count) -> assertThat(count).isLessThanOrEqualTo(12));
     * }</pre>
     *
     * @param page the settings page
     * @param player the player who views the page, such as a player of {@link #operator(String...)}
     * @return the number of settings for the plain title path of each page, in order: the page, such as
     *     {@code Gym Data}, then each group page, such as {@code Gym Data > Battle}
     */
    public static Map<String, Integer> fieldCounts(SettingsPage page, PlayerReference player) {
        TineTesting.bootstrap();
        return page.fieldCounts(player);
    }

    /**
     * Gives {@code Mods.pokemon()} the Pokémon mod of the tests, without features and names. Each call starts from
     * none again, so give the features of each test after the call.
     *
     * @return the Pokémon mod of the tests
     */
    public static synchronized TestPokemon pokemon() {
        TineTesting.bootstrap();
        POKEMON.clear();
        if (!Mods.isDelegatePresent(PokemonDelegate.class)) {
            Mods.activateForTesting(ModExtension.builder()
                    .modId(POKEMON_ID)
                    .mainClass(TineTesting.class)
                    .proxy(ModExtension.Loader.ALL, POKEMON::delegate)
                    .delegates(PokemonDelegate.class)
                    .language(ModExtension.Language.JAVA)
                    .priority(ModExtension.Priority.HIGHEST)
                    .build()
            );
        }

        return POKEMON;
    }

    /**
     * Removes the Pokémon mod of the tests, so that {@code Mods.pokemon()} throws again. It resets the extensions of
     * {@code Mods} and gives Atlantis the mod loader of the tests again.
     */
    public static synchronized void noPokemon() {
        POKEMON.clear();
        Mods.resetForTesting();
        TineTesting.activate(TineTesting.loader());
    }

    /**
     * Makes a test player and keeps its permissions.
     *
     * @param level the operator level, from 0 to 4
     * @param nodes the permission nodes of the player
     * @return the player
     */
    private static PlayerReference player(int level, String... nodes) {
        TineTesting.bootstrap();
        var uuid = UUID.randomUUID();
        PLAYERS.put(uuid, new TestPlayer(level, Set.of(nodes)));
        return PlayerReference.get(uuid);
    }

    /**
     * Gets the mod loader of the tests, and makes it on the first call.
     *
     * @return the loader
     */
    private static TestLoader loader() {
        var current = loader;
        if (current != null) {
            return current;
        }

        try {
            var dir = Files.createTempDirectory("tine-test");
            dir.toFile().deleteOnExit();
            current = new TestLoader(dir, PLAYERS::get);
            loader = current;
            return current;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not make the config directory of the tests", e);
        }
    }

    /**
     * Makes the loader the active mod loader of {@code Mods}.
     *
     * @param loader the loader
     */
    private static void activate(TestLoader loader) {
        Mods.activateForTesting(ModExtension.builder()
                .modId("atlantis_test_loader")
                .mainClass(TineTesting.class)
                .proxy(ModExtension.Loader.ALL, () -> loader)
                .delegates(ModLoaderDelegate.class)
                .modLoader()
                .language(ModExtension.Language.JAVA)
                .priority(ModExtension.Priority.HIGHEST)
                .build()
        );
    }

    /**
     * The permissions of a test player.
     *
     * @param level the operator level, from 0 to 4
     * @param nodes the nodes that the player has whatever their default
     */
    record TestPlayer(int level, Set<String> nodes) {

        /**
         * Checks a node.
         *
         * @param node the permission node
         * @param fallback the default of the node
         * @return {@code true} if the player has the node, or the default allows the level of the player
         */
        boolean has(String node, PermissionDefault fallback) {
            return this.nodes.contains(node) || fallback.test(this.level);
        }
    }
}
