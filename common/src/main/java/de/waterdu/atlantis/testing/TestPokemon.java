package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonFeature;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UParty;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.PokemonItems;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A Pokémon mod for the unit tests of an addon, from {@link AddonTesting#pokemon()}. {@code Mods.pokemon()} gives it.
 * It supports the features that the test gives, and gives the names of trainer AIs, boss tiers and battle gimmicks that
 * the test gives. These are the values that editor pages show. For the pages that show a team it has:
 *
 * <ul>
 *     <li>A party and a PC for each player, which are empty until the test fills them with
 *     {@link #party(PlayerReference, UPokemon[])} and {@link #pc(PlayerReference, UPokemon[])}. They change as on a
 *     server: {@code give}, {@code add}, {@code set}, {@code swap}, {@code remove} and {@code find} work.</li>
 *     <li>A Poké Ball item: {@code pokeBallItem(name)} gives a stack of {@link PokemonItems#POKE_BALL} for each name. The
 *     tests have no item of a Pokémon mod, so it is the fallback, a snowball.</li>
 * </ul>
 *
 * The mod has no Pokémon of its own: the test gives its own {@link UPokemon} objects, such as mocks. The other methods
 * of {@link PokemonDelegate} throw {@link UnsupportedOperationException}, except for default methods that need none of
 * them.
 *
 * <pre>{@code
 * AddonTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
 * AddonTesting.pokemon().party(challenger, pikachu, eevee).pc(challenger, snorlax);
 * }</pre>
 */
public final class TestPokemon {

    private final Set<PokemonFeature> features = Collections.synchronizedSet(EnumSet.noneOf(PokemonFeature.class));
    private final Map<UUID, TestParty> parties = new ConcurrentHashMap<>();
    private final Map<UUID, TestPC> pcs = new ConcurrentHashMap<>();
    private volatile List<String> trainerAIs = List.of();
    private volatile List<String> bossTiers = List.of();
    private volatile List<String> battleGimmicks = List.of();
    private final PokemonDelegate delegate;

    /**
     * Creates the mod, with no features and no names.
     */
    TestPokemon() {
        this.delegate = (PokemonDelegate) Proxy.newProxyInstance(PokemonDelegate.class.getClassLoader(), new Class<?>[] {PokemonDelegate.class}, this::invoke);
    }

    /**
     * Adds features that the mod supports.
     *
     * @param features the features
     * @return this mod
     */
    public TestPokemon supports(PokemonFeature... features) {
        this.features.addAll(Arrays.asList(features));
        return this;
    }

    /**
     * Makes the mod support every feature.
     *
     * @return this mod
     */
    public TestPokemon supportsAll() {
        return this.supports(PokemonFeature.values());
    }

    /**
     * Sets the names that {@link PokemonDelegate#trainerAIs()} gives.
     *
     * @param names the names
     * @return this mod
     */
    public TestPokemon trainerAIs(String... names) {
        this.trainerAIs = List.of(names);
        return this;
    }

    /**
     * Sets the names that {@link PokemonDelegate#bossTiers()} gives.
     *
     * @param names the names
     * @return this mod
     */
    public TestPokemon bossTiers(String... names) {
        this.bossTiers = List.of(names);
        return this;
    }

    /**
     * Sets the names that {@link PokemonDelegate#battleGimmicks()} gives.
     *
     * @param names the names
     * @return this mod
     */
    public TestPokemon battleGimmicks(String... names) {
        this.battleGimmicks = List.of(names);
        return this;
    }

    /**
     * Sets the party of a player: it empties the party, then puts the Pokémon in the first slots, in order.
     *
     * @param player the player, such as a player of {@link AddonTesting#player(String...)}
     * @param pokemon the Pokémon, at most {@link UParty#SIZE}
     * @return this mod
     * @throws IllegalArgumentException if there are more Pokémon than slots
     */
    public TestPokemon party(PlayerReference player, UPokemon<?>... pokemon) {
        this.partyOf(player.uuid()).fill(pokemon);
        return this;
    }

    /**
     * Sets the PC of a player: it empties the PC, then puts the Pokémon in the first slots of the first box, and on in
     * the next boxes, in order. The PC has 30 boxes of 30 slots.
     *
     * @param player the player, such as a player of {@link AddonTesting#player(String...)}
     * @param pokemon the Pokémon
     * @return this mod
     * @throws IllegalArgumentException if there are more Pokémon than slots
     */
    public TestPokemon pc(PlayerReference player, UPokemon<?>... pokemon) {
        this.pcOf(player.uuid()).fill(pokemon);
        return this;
    }

    /**
     * Gets the delegate that {@code Mods.pokemon()} gives.
     *
     * @return the delegate
     */
    PokemonDelegate delegate() {
        return this.delegate;
    }

    /**
     * Removes the features, the names, the parties and the PCs.
     */
    void clear() {
        this.features.clear();
        this.parties.clear();
        this.pcs.clear();
        this.trainerAIs = List.of();
        this.bossTiers = List.of();
        this.battleGimmicks = List.of();
    }

    /**
     * Gets the party of a player, and makes an empty one on the first call.
     *
     * @param player the UUID of the player
     * @return the party
     */
    private TestParty partyOf(UUID player) {
        return this.parties.computeIfAbsent(player, uuid -> new TestParty(uuid, this.pcOf(uuid)));
    }

    /**
     * Gets the PC of a player, and makes an empty one on the first call.
     *
     * @param player the UUID of the player
     * @return the PC
     */
    private TestPC pcOf(UUID player) {
        return this.pcs.computeIfAbsent(player, TestPC::new);
    }

    /**
     * Answers a call to the delegate.
     *
     * @param proxy the delegate
     * @param method the method
     * @param args the arguments, or {@code null} for none
     * @return the result
     * @throws Throwable if a default method throws
     * @throws UnsupportedOperationException for a method that the test mod does not have
     */
    private Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "TestPokemon" + this.features;
            };
        }

        return switch (method.getName()) {
            case "supports" -> this.features.contains((PokemonFeature) args[0]);
            case "trainerAIs" -> new ArrayList<>(this.trainerAIs);
            case "bossTiers" -> new ArrayList<>(this.bossTiers);
            case "battleGimmicks" -> new ArrayList<>(this.battleGimmicks);
            case "party" -> this.partyOf(((PlayerReference) args[0]).uuid());
            case "pc" -> this.pcOf(((PlayerReference) args[0]).uuid());
            case "pokeBallItem" -> PokemonItems.POKE_BALL.stack();
            default -> {
                if (method.isDefault()) {
                    yield InvocationHandler.invokeDefault(proxy, method, args);
                }

                throw new UnsupportedOperationException("The test Pokémon mod has no " + method.getName() + ". Test this code on a server with a Pokémon mod.");
            }
        };
    }
}
