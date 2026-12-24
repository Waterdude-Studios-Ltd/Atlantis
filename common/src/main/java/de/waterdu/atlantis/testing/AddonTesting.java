package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.InMemoryConfigs;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.auto.BasicData;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.auto.FileProperties;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.lang.LangEntry;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.lang.Message;
import de.waterdu.atlantis.mod.ModExtension;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lets the unit tests of an addon build its pages and run its code without a server. Call {@link #bootstrap()} first,
 * for example in a {@code @BeforeAll} method. It starts the registries of Minecraft and gives Atlantis a mod loader
 * without a server:
 *
 * <ul>
 *     <li>{@code ServerUtils.server()} gives {@code null}, and the registries of the server are
 *     {@code RegistryAccess.EMPTY}. {@code ConfigurableItemStack.stack()} gives the item of an item ID, without the
 *     components that need the registries of a server.</li>
 *     <li>{@code CONFIG.orElse(...)} and {@code de.waterdu.atlantis.Settings.get()} give their defaults, and the
 *     config directory is a new temporary directory.</li>
 *     <li>Permission checks of the players of {@link #player(String...)} and {@link #operator(String...)} give the
 *     nodes of that player, so a page with gates builds. Each test player has a name, such as {@code Player1}, and
 *     the player data of Atlantis, so {@code AtlantisData.headItem(uuid)} and {@link PlayerReference#skull()} give a
 *     head with the name and the UUID of the player. Any other UUID gives a plain head.</li>
 *     <li>The configs of the addon are not registered until the test calls {@link #configs(Class[])}. Then the
 *     accessors of the addon give their instances from memory. {@link #beginLoad(String)} starts a load of the configs
 *     that the test ends, and {@link #clearConfigs()} gives the mod back the configs and the loads that it had.</li>
 *     <li>{@code Mods.pokemon()} throws until the test calls {@link #pokemon()}.</li>
 * </ul>
 *
 * <pre>{@code
 * @BeforeAll
 * static void bootstrap() {
 *     AddonTesting.bootstrap();
 * }
 *
 * @Test
 * void theStartPageShowsEachPart() {
 *     assertEquals(5, AddonTesting.buttons(new StartUI(), AddonTesting.operator()).size());
 *     assertEquals(2, AddonTesting.buttons(new StartUI(), AddonTesting.player()).size());
 * }
 *
 * @Test
 * void theBattlePageOffersTheAIsOfTheMod() {
 *     AddonTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
 *     AddonTesting.buttons(new BattleUI(data, null), AddonTesting.operator());
 * }
 * }</pre>
 *
 * <p>The tests run without the mixins of Atlantis, so the methods that Atlantis adds to Minecraft classes, such as
 * {@code player.audience()}, do not exist there. A test that needs a player object, a level or a battle belongs in a
 * test on a server. There is no {@code ServerPlayer} in a unit test, so a page takes each player that it shows or
 * changes as a {@link PlayerReference}, as {@link Page} gives the viewer: then it builds here for a test player,
 * who is not online.
 */
public final class AddonTesting {

    private static final String POKEMON_ID = "atlantis_test_pokemon";
    /**
     * The time between two clicks of a test, in milliseconds. It is longer than the longest pause that a confirmed button
     * needs, and shorter than the time that it waits.
     */
    private static final long CLICK_PAUSE = 1600;
    private static final AtomicLong CLICK_TIME = new AtomicLong();
    private static final String LEGACY_CODES = "0123456789abcdefklmnorABCDEFKLMNOR";
    private static final Map<UUID, TestPlayer> PLAYERS = new ConcurrentHashMap<>();
    private static final TestPokemon POKEMON = new TestPokemon();
    private static final Map<String, InMemoryConfigs.State> STATES = new LinkedHashMap<>();
    private static final Set<String> LANG_OWNERS = new LinkedHashSet<>();
    private static final AtomicInteger PLAYER_NUMBER = new AtomicInteger();
    private static volatile @Nullable TestLoader loader;
    private static volatile boolean minecraft;

    private AddonTesting() {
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
            AddonTesting.activate(AddonTesting.loader());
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
        return AddonTesting.player(0, nodes);
    }

    /**
     * Makes a test player with operator level 4. The player has the given nodes, and each node whose default is not
     * {@link PermissionDefault#NONE}.
     *
     * @param nodes the permission nodes of the player, such as nodes whose default is {@link PermissionDefault#NONE}
     * @return the player, who is not online
     */
    public static PlayerReference operator(String... nodes) {
        return AddonTesting.player(PermissionDefault.OWNER.level(), nodes);
    }

    /**
     * Builds the buttons of a page for a player, as the page does when it opens.
     *
     * @param page the page
     * @param player the player who views the page, such as a player of {@link #operator(String...)}
     * @return the buttons, in the order that the page adds them
     */
    public static List<Button> buttons(Page page, PlayerReference player) {
        AddonTesting.bootstrap();
        List<Button> buttons = new ArrayList<>();
        page.addButtons(player, ButtonCollector.of(buttons::add));
        return buttons;
    }

    /**
     * Takes permission nodes from a test player, whatever their defaults, for example after a page is built, to check
     * that a change on the page is refused. {@link #allow(PlayerReference, String...)} gives them back.
     *
     * <pre>{@code
     * var admin = AddonTesting.operator();
     * var page = new StartUI();
     * var toggle = AddonTesting.buttons(page, admin).get(2);
     * AddonTesting.deny(admin, StartUI.EDITOR);
     * assertThat(AddonTesting.click(page, admin, toggle)).isFalse();
     * }</pre>
     *
     * @param player a player of {@link #player(String...)} or {@link #operator(String...)}
     * @param nodes the nodes to take
     * @throws IllegalArgumentException if the player is not a test player
     */
    public static void deny(PlayerReference player, String... nodes) {
        var permissions = AddonTesting.permissions(player);
        for (var node : nodes) {
            permissions.nodes().remove(node);
            permissions.denied().add(node);
        }
    }

    /**
     * Gives permission nodes to a test player, whatever their defaults, and ends a {@link #deny} of them.
     *
     * @param player a player of {@link #player(String...)} or {@link #operator(String...)}
     * @param nodes the nodes to give
     * @throws IllegalArgumentException if the player is not a test player
     */
    public static void allow(PlayerReference player, String... nodes) {
        var permissions = AddonTesting.permissions(player);
        for (var node : nodes) {
            permissions.denied().remove(node);
            permissions.nodes().add(node);
        }
    }

    /**
     * Clicks a button of a page with a single left click, as {@link #click(Page, PlayerReference, Button, Click.Button,
     * Click.Style)} does.
     *
     * @param page the page
     * @param player the player who clicks
     * @param button a button that {@link #buttons(Page, PlayerReference)} gave for the page and the player
     * @return {@code true} if the click reached the button, or {@code false} if the page refused it
     */
    public static boolean click(Page page, PlayerReference player, Button button) {
        return AddonTesting.click(page, player, button, Click.Button.LEFT, Click.Style.NORMAL);
    }

    /**
     * Clicks a button of a page as a server does: the page checks the click first ({@link Page#acceptsClick}, which
     * checks the permission gates of an editor page again), then {@link Page#onButtonClick} and the click handlers of
     * the button run, on the calling thread. The click has no shown buttons ({@link Click#buttons()} is
     * {@code null}), so a handler that changes the shown page of the click, such as {@link Click#next()}, fails here.
     * Each click is a single click, and its time is more than a second after the click before it, so two calls confirm a
     * button of {@code ConfirmedButtons.confirmed}. After some quick calls, this time is ahead of the real time: do not
     * sleep to let a confirmation run out, and do not mix these calls with real container clicks of the same player, which
     * then count as too early.
     *
     * @param page the page
     * @param player the player who clicks
     * @param button a button that {@link #buttons(Page, PlayerReference)} gave for the page and the player
     * @param mouse the mouse button
     * @param style the click style, such as {@link Click.Style#SHIFT}
     * @return {@code true} if the click reached the button, or {@code false} if the page refused it
     */
    public static boolean click(Page page, PlayerReference player, Button button, Click.Button mouse, Click.Style style) {
        AddonTesting.bootstrap();
        if (!page.acceptsClick(player, button)) {
            return false;
        }

        var time = CLICK_TIME.updateAndGet(last -> Math.max(System.currentTimeMillis(), last + CLICK_PAUSE));
        var click = new Click(player, null, button.index(), button.page(), button.group(), mouse, style, Click.Rate.SINGLE, time);
        page.onButtonClick(player, button.index(), click);
        for (var task : button.onClickTasks()) {
            task.perform(page, click);
        }

        return true;
    }

    /**
     * Gets the permissions of a test player.
     *
     * @param player the player
     * @return the permissions
     * @throws IllegalArgumentException if the player is not a test player
     */
    private static TestPlayer permissions(PlayerReference player) {
        var permissions = PLAYERS.get(player.uuid());
        if (permissions == null) {
            throw new IllegalArgumentException(player.uuid() + " is not a test player of AddonTesting");
        }

        return permissions;
    }

    /**
     * Finds the navigation buttons ({@link Button#isNavigation()}) that a page puts in its chest rows, which hold only
     * content. A test of a page that hides the inventory checks that the list is empty:
     *
     * <pre>{@code
     * assertThat(AddonTesting.navigationInChest(new GymsUI(...), AddonTesting.player())).isEmpty();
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
        return AddonTesting.buttons(page, player).stream()
                .filter(button -> button.isNavigation() && navigation.isInChest(button.index()))
                .toList();
    }

    /**
     * Makes a page wait to open for a test player, as {@code AtlantisUI.open(player, page, true)} does on a server for
     * a player with a screen open. Then {@code AtlantisUI.waitingPage(player)}, {@code isOpenOrWaiting(...)} and
     * {@code dropWaiting(...)} find it, so a test checks code that offers or drops a page. The page never opens. A test
     * that leaves it drops it after the test with {@code AtlantisUI.dropWaiting(player, page -> true)}.
     *
     * <pre>{@code
     * var player = AddonTesting.player();
     * AddonTesting.waitToOpen(player, new TeamSelectionUI(challenge));
     * queue.cancel(player);
     * assertThat(AtlantisUI.waitingPage(player)).isNull();
     * }</pre>
     *
     * @param player the player, such as a player of {@link #player(String...)}
     * @param page the page that waits
     */
    public static void waitToOpen(PlayerReference player, Page page) {
        AddonTesting.bootstrap();
        AtlantisUI.waitForTesting(player, page);
    }

    /**
     * Counts the settings that a settings page and each page of its groups show to a player, so that a test can keep
     * each page at about a dozen settings. A setting that the player may not use counts, as its barrier shows. A group
     * that shows one setting in its place counts as that setting, and has no page.
     *
     * <pre>{@code
     * var counts = AddonTesting.fieldCounts(new GymDataUI(data, null), AddonTesting.operator());
     * assertThat(counts).allSatisfy((page, count) -> assertThat(count).isLessThanOrEqualTo(12));
     * }</pre>
     *
     * @param page the settings page
     * @param player the player who views the page, such as a player of {@link #operator(String...)}
     * @return the number of settings for the plain title path of each page, in order: the page, such as
     *     {@code Gym Data}, then each group page, such as {@code Gym Data > Battle}
     */
    public static Map<String, Integer> fieldCounts(SettingsPage page, PlayerReference player) {
        AddonTesting.bootstrap();
        return page.fieldCounts(player);
    }

    /**
     * Registers config classes of an addon in memory, each with a new instance from its public constructor without
     * parameters, and makes the configs of their mods ready. Then the accessors of the addon work as on a server:
     * {@code CONFIG.get(Settings.class)} gives the instance, and {@code CONFIG.all(Gym.class)},
     * {@code CONFIG.loadedData(Player.class, uuid)} give the instances that the test
     * puts with {@link #put(Configuration)} and {@link #playerData(PlayerReference, PlayerData)}. No file is read or
     * written: the configs keep everything in memory, and a save does nothing. The storage of the annotation, and a
     * storage provider, are not used. A class that this method registered before gets a new instance and no data.
     *
     * <pre>{@code
     * @BeforeEach
     * void configs() {
     *     AddonTesting.configs(Settings.class, Menus.class, Gym.class, Player.class);
     * }
     *
     * @AfterEach
     * void clearConfigs() {
     *     AddonTesting.clearConfigs();
     * }
     * }</pre>
     *
     * @param classes the config classes, each with {@code @FileBackedObject}, {@code @BasicConfiguration} or
     *     {@code @BasicData}
     * @throws IllegalArgumentException if a class has no config annotation or no public constructor without parameters
     */
    @SafeVarargs
    public static synchronized void configs(Class<? extends Configuration>... classes) {
        AddonTesting.bootstrap();
        AddonTesting.atlantisData();
        var mods = new LinkedHashSet<String>();
        for (var clazz : classes) {
            var properties = AddonTesting.properties(clazz);
            STATES.computeIfAbsent(properties.mod(), InMemoryConfigs::snapshot);
            AddonTesting.register(properties, clazz);
            mods.add(properties.mod());
        }

        mods.forEach(InMemoryConfigs::load);
    }

    /**
     * Puts an instance in the config of its class, which {@link #configs(Class[])} registered. An instance of
     * {@code Data}, such as a gym, is added to the instances of the config, and replaces an instance with the same
     * UUID. Any other instance, such as settings, replaces the configuration.
     *
     * <pre>{@code
     * var gym = AddonTesting.put(new Gym());
     * AddonTesting.put(new Settings()).maxGyms = 3;
     * }</pre>
     *
     * @param instance the instance
     * @param <T> the configuration type
     * @return the instance
     * @throws IllegalStateException if the class of the instance is not registered
     */
    public static <T extends Configuration> T put(T instance) {
        var config = AddonTesting.config(instance);
        if (config.isData()) {
            if (!config.put(instance)) {
                throw new IllegalStateException(instance.getClass().getName() + " is not the data class of its config");
            }

            return instance;
        }

        config.container().set(config, instance);
        return instance;
    }

    /**
     * Makes player data the loaded data of a test player: it gives the data the UUID of the player, and the name of
     * the player if the data has no name, then puts it with {@link #put(Configuration)}.
     *
     * <pre>{@code
     * var viewer = AddonTesting.player();
     * AddonTesting.playerData(viewer, new Player()).badges().add(badge);
     * }</pre>
     *
     * @param player the player, such as a player of {@link #player(String...)}
     * @param data the player data
     * @param <T> the player data type
     * @return the data
     * @throws IllegalStateException if the class of the data is not registered
     */
    public static <T extends PlayerData> T playerData(PlayerReference player, T data) {
        data.setUUID(player.uuid());
        var name = data.name();
        if (name == null || name.isEmpty()) {
            data.setName(player.name());
        }

        return AddonTesting.put(data);
    }

    /**
     * Starts a load of the configs of a mod that the test ends, as a reload of the files that takes time. Until the
     * test calls {@link Load#complete()} or {@link Load#fail()}, {@code CONFIG.isLoading()} of the mod gives
     * {@code true}, and {@code CONFIG.loaded()} gives a future that is not complete. So a test checks what the addon
     * does while its files load, and what its tasks that wait for the files do after the load. The load reads no file.
     * Call it after {@link #configs(Class[])}, whose own load completes at once. {@link #clearConfigs()} ends the load
     * state.
     *
     * <pre>{@code
     * AddonTesting.configs(Settings.class);
     * var load = AddonTesting.beginLoad(Shop.ID);
     * var opened = Shop.CONFIG.loaded().thenApply(success -> Shop.open());
     * assertThat(Shop.CONFIG.isLoading()).isTrue();
     *
     * load.complete();
     * assertThat(opened).isCompleted();
     * }</pre>
     *
     * @param mod the ID of the mod, such as the ID of the addon
     * @return the load, which the test completes
     */
    public static synchronized Load beginLoad(String mod) {
        AddonTesting.bootstrap();
        STATES.computeIfAbsent(mod, InMemoryConfigs::snapshot);
        var read = new CompletableFuture<Boolean>();
        InMemoryConfigs.beginLoad(mod, read);
        return new Load(read);
    }

    /**
     * Changes the text of a lang entry until the next {@link #clearConfigs()}. The other entries keep their texts, or
     * their defaults if the lang file of the mod is not loaded, which it is not in a unit test. The prefixes stay too:
     *
     * <pre>{@code
     * AddonTesting.text(Strings.Page.Previous, "<blue>Back a Page");
     * }</pre>
     *
     * @param entry the lang entry, a constant of the generated {@code Strings} class
     * @param text the text to use, with the same placeholders as the default
     */
    public static synchronized void text(LangEntry entry, String text) {
        AddonTesting.text(entry, Message.of(text));
    }

    /**
     * Same as {@link #text(LangEntry, String)}, with a message that can have an article and a plural.
     *
     * @param entry the lang entry, a constant of the generated {@code Strings} class
     * @param message the text to use. The test can change the message afterwards without effect.
     */
    public static synchronized void text(LangEntry entry, Message message) {
        LangRegistry.setForTesting(entry.mod(), entry.path(), message);
        LANG_OWNERS.add(entry.mod());
    }

    /**
     * Gives each mod of {@link #configs(Class[])} and {@link #beginLoad(String)} back the configs that it had before
     * the first of these calls since the last {@code clearConfigs()}, and makes it ready or not ready, and loading or
     * loaded, as it was then. The configs of the calls go, with their instances, and a config that a call replaced
     * comes back with its instances. So an addon has no configs after that, and {@code CONFIG.isLoading()} gives
     * {@code true} again, as before its first load. Atlantis has its configs of the tests again and is not ready, also
     * after a test registered configs of Atlantis such as {@code de.waterdu.atlantis.Settings}. Call it after each
     * test, so that the next test starts without them. The lang texts of {@link #text(LangEntry, String)} go back to
     * what they were before the first of these calls.
     */
    public static synchronized void clearConfigs() {
        STATES.values().forEach(InMemoryConfigs::restore);
        STATES.clear();
        LANG_OWNERS.forEach(LangRegistry::restoreForTesting);
        LANG_OWNERS.clear();
    }

    /**
     * Finds the legacy codes in the defaults of a config class, such as {@code &c}, {@code §l} or
     * {@code &#FF0000}. Defaults are written with MiniMessage tags ({@code "<red>No spaces!"}), never with legacy
     * codes; an owner may still write codes in the file. {@code &&} is an escaped {@code &}, not a code. An addon test
     * checks that there are none:
     *
     * <pre>{@code
     * assertThat(AddonTesting.legacyCodes(Menus.class)).isEmpty();
     * }</pre>
     *
     * @param clazz the config class, with a public constructor without parameters. Its {@link String} and
     *     {@link Message} fields that are not static or transient are read.
     * @return the legacy codes of each text that has one, in the order of the text, by field name
     * @throws IllegalArgumentException if the class has no public constructor without parameters
     */
    public static Map<String, List<String>> legacyCodes(Class<? extends Configuration> clazz) {
        var found = new LinkedHashMap<String, List<String>>();
        AddonTesting.texts(clazz).forEach((field, text) -> {
            var codes = AddonTesting.legacyCodes(text);
            if (!codes.isEmpty()) {
                found.put(field, codes);
            }
        });
        return found;
    }

    /**
     * Finds the legacy codes in a text, from left to right.
     *
     * @param text the text
     * @return each code as it is written, such as {@code &c} or {@code &#ff0000}
     */
    private static List<String> legacyCodes(String text) {
        var codes = new ArrayList<String>();
        var index = 0;
        while (index < text.length() - 1) {
            var c = text.charAt(index);
            var next = text.charAt(index + 1);
            if (c == '&' && next == '&') {
                index += 2;
                continue;
            }

            if ((c == '&' || c == '§') && next == '#' && text.length() >= index + 8 && text.substring(index + 2, index + 8).chars().allMatch(digit -> Character.digit(digit, 16) >= 0)) {
                codes.add(text.substring(index, index + 8));
                index += 8;
                continue;
            }

            if ((c == '&' || c == '§') && LEGACY_CODES.indexOf(next) >= 0) {
                codes.add(text.substring(index, index + 2));
                index += 2;
                continue;
            }

            index++;
        }

        return codes;
    }

    /**
     * Gets the texts of a new instance of a config class: its {@link String} and {@link Message} fields that are not
     * static or transient.
     *
     * @param clazz the config class
     * @return the text of each field, by field name, in the order of the fields
     * @throws IllegalArgumentException if the class has no public constructor without parameters
     */
    private static Map<String, String> texts(Class<? extends Configuration> clazz) {
        Configuration instance;
        try {
            instance = clazz.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(clazz.getName() + " needs a public constructor without parameters", e);
        }

        var texts = new LinkedHashMap<String, String>();
        for (var field : clazz.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers()) || (field.getType() != String.class && field.getType() != Message.class) || !field.trySetAccessible()) {
                continue;
            }

            try {
                var value = field.get(instance);
                if (value instanceof String string) {
                    texts.put(field.getName(), string);
                } else if (value instanceof Message message) {
                    texts.put(field.getName(), message.get(true, true).get());
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Could not read " + clazz.getName() + "." + field.getName(), e);
            }
        }

        return texts;
    }

    /**
     * Gives {@code Mods.pokemon()} the Pokémon mod of the tests, without features and names, and with an empty party
     * and PC for each player. Each call starts from none again, so give the features and the Pokémon of each test after
     * the call:
     *
     * <pre>{@code
     * AddonTesting.pokemon().party(challenger, pikachu).pc(challenger, eevee);
     * }</pre>
     *
     * @return the Pokémon mod of the tests
     */
    public static synchronized TestPokemon pokemon() {
        AddonTesting.bootstrap();
        POKEMON.clear();
        if (!Mods.isDelegatePresent(PokemonDelegate.class)) {
            Mods.activateForTesting(ModExtension.builder()
                    .modId(POKEMON_ID)
                    .mainClass(AddonTesting.class)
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
        AddonTesting.activate(AddonTesting.loader());
    }

    /**
     * Makes a test player and keeps its permissions.
     *
     * @param level the operator level, from 0 to 4
     * @param nodes the permission nodes of the player
     * @return the player
     */
    private static PlayerReference player(int level, String... nodes) {
        AddonTesting.bootstrap();
        AddonTesting.atlantisData();
        var uuid = UUID.randomUUID();
        var name = "Player" + PLAYER_NUMBER.incrementAndGet();
        var given = ConcurrentHashMap.<String>newKeySet();
        given.addAll(List.of(nodes));
        PLAYERS.put(uuid, new TestPlayer(level, given, ConcurrentHashMap.newKeySet()));
        UUIDNameCache.add(name, uuid);

        var data = new AtlantisPlayer();
        data.setUUID(uuid);
        data.setName(name);
        Atlantis.CONFIG.config(AtlantisPlayer.class).put(data);
        return PlayerReference.get(uuid);
    }

    /**
     * Registers the name cache and the player data of Atlantis in memory if they are not registered, so that
     * {@link PlayerReference#name()}, {@link PlayerReference#skull()} and player data with a name work. The configs of
     * Atlantis stay not ready, so that {@code Settings.get()} still gives its defaults.
     */
    private static void atlantisData() {
        if (AtlantisConfig.findOwnerMod(UUIDNameCache.class) == null) {
            InMemoryConfigs.register(Atlantis.ID, "uuids.json", UUIDNameCache.class, new UUIDNameCache());
        }

        if (AtlantisConfig.findOwnerMod(AtlantisPlayer.class) == null) {
            InMemoryConfigs.register(Atlantis.ID, AddonTesting.properties(AtlantisPlayer.class).path(), AtlantisPlayer.class, new AtlantisPlayer());
        }
    }

    /**
     * Gets the file properties of the config annotation of a class.
     *
     * @param clazz the config class
     * @return the properties
     * @throws IllegalArgumentException if the class has no config annotation
     */
    private static FileProperties properties(Class<? extends Configuration> clazz) {
        var fbo = clazz.getAnnotation(FileBackedObject.class);
        if (fbo != null) {
            return new FileProperties(fbo);
        }

        var configuration = clazz.getAnnotation(BasicConfiguration.class);
        if (configuration != null) {
            return new FileProperties(configuration, clazz);
        }

        var data = clazz.getAnnotation(BasicData.class);
        if (data != null) {
            return new FileProperties(data, clazz);
        }

        throw new IllegalArgumentException(clazz.getName() + " has no config annotation");
    }

    /**
     * Registers a config class in memory with a new instance.
     *
     * @param properties the file properties of the class
     * @param clazz the config class
     * @param <T> the configuration type
     * @throws IllegalArgumentException if the class has no public constructor without parameters
     */
    private static <T extends Configuration> void register(FileProperties properties, Class<T> clazz) {
        T instance;
        try {
            instance = clazz.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(clazz.getName() + " needs a public constructor without parameters", e);
        }

        InMemoryConfigs.register(properties.mod(), properties.path(), clazz, instance);
    }

    /**
     * Finds the registered config of the class of an instance.
     *
     * @param instance the instance
     * @param <T> the configuration type
     * @return the config
     * @throws IllegalStateException if the class is not registered
     */
    @SuppressWarnings("unchecked")
    private static <T extends Configuration> Config<T> config(T instance) {
        var clazz = (Class<T>) instance.getClass();
        var mod = AtlantisConfig.findOwnerMod(clazz);
        if (mod == null) {
            throw new IllegalStateException(clazz.getName() + " is not registered. Call AddonTesting.configs(" + clazz.getSimpleName() + ".class) first.");
        }

        return AtlantisConfigProxy.of(mod).config(clazz);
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
            var dir = Files.createTempDirectory("addon-test");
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
                .mainClass(AddonTesting.class)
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
     * @param denied the nodes that the player does not have whatever their default
     */
    record TestPlayer(int level, Set<String> nodes, Set<String> denied) {

        /**
         * Checks a node.
         *
         * @param node the permission node
         * @param fallback the default of the node
         * @return {@code false} if the node is denied, else {@code true} if the player has the node, or the default
         *     allows the level of the player
         */
        boolean has(String node, PermissionDefault fallback) {
            return !this.denied.contains(node) && (this.nodes.contains(node) || fallback.test(this.level));
        }
    }

    /**
     * A load of the configs of a mod that a test started with {@link #beginLoad(String)}, and that ends when the test
     * completes it.
     */
    public static final class Load {

        private final CompletableFuture<Boolean> read;

        /**
         * Creates the load.
         *
         * @param read the future that ends the load
         */
        private Load(CompletableFuture<Boolean> read) {
            this.read = read;
        }

        /**
         * Ends the load without failures: {@code CONFIG.loaded()} completes with {@code true}, and
         * {@code CONFIG.isLoading()} gives {@code false} if no other load is in progress. The tasks that wait for the
         * load run in this call. A second call does nothing.
         */
        public void complete() {
            this.read.complete(true);
        }

        /**
         * Ends the load as a load in which a file failed to read: {@code CONFIG.loaded()} completes with
         * {@code false}. The tasks that wait for the load run in this call. A second call does nothing.
         */
        public void fail() {
            this.read.complete(false);
        }
    }
}
