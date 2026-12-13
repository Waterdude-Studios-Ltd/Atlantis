package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonFeature;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * A Pokémon mod for the unit tests of a Tine, from {@link TineTesting#pokemon()}. {@code Mods.pokemon()} gives it.
 * It supports the features that the test gives, and gives the names of trainer AIs, boss tiers and battle gimmicks that
 * the test gives. These are the values that editor pages show. The other methods of {@link PokemonDelegate} throw
 * {@link UnsupportedOperationException}, except for default methods that need none of them.
 *
 * <pre>{@code
 * TineTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
 * }</pre>
 */
public final class TestPokemon {

    private final Set<PokemonFeature> features = Collections.synchronizedSet(EnumSet.noneOf(PokemonFeature.class));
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
     * Gets the delegate that {@code Mods.pokemon()} gives.
     *
     * @return the delegate
     */
    PokemonDelegate delegate() {
        return this.delegate;
    }

    /**
     * Removes the features and the names.
     */
    void clear() {
        this.features.clear();
        this.trainerAIs = List.of();
        this.bossTiers = List.of();
        this.battleGimmicks = List.of();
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
            default -> {
                if (method.isDefault()) {
                    yield InvocationHandler.invokeDefault(proxy, method, args);
                }

                throw new UnsupportedOperationException("The test Pokémon mod has no " + method.getName() + ". Test this code on a server with a Pokémon mod.");
            }
        };
    }
}
