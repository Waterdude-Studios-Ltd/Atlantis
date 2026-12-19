package de.waterdu.atlantis.util.item;

import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.testing.AddonTesting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link PokemonItem} and {@link PokemonItems}. The tests mark the mods as installed with
 * {@link Mods#activateForTesting}, so the registry has none of their items.
 */
class PokemonItemsTest {

    private static final PokemonItem STATIC_FIELD = PokemonItems.THUNDER_STONE;

    /**
     * Starts the registries and the mod loader of the tests, without a Pokémon mod.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Deactivates the Pokémon mods after each test.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that the fallback counts when no Pokémon mod is installed.
     */
    @Test
    void withoutAPokemonModTheFallbackCounts() {
        assertThat(PokemonItems.namespace()).isEqualTo("minecraft");
        assertThat(PokemonItems.THUNDER_STONE.id()).isEqualTo("minecraft:lightning_rod");
        assertThat(PokemonItems.THUNDER_STONE.isFallback()).isTrue();
        assertThat(PokemonItems.THUNDER_STONE.item()).isEqualTo(Items.LIGHTNING_ROD);
        assertThat(PokemonItems.THUNDER_STONE.stack(3).getCount()).isEqualTo(3);
        assertThat(PokemonItems.THUNDER_STONE.configurable().item()).isEqualTo(Items.LIGHTNING_ROD);
    }

    /**
     * Checks that the item of Cobblemon counts with Cobblemon, and the fallback when Cobblemon has none. The item of
     * Cobblemon is not in the registry of the test, so {@code item()} gives the fallback item.
     */
    @Test
    void withCobblemonTheCobblemonItemCounts() {
        Mods.activateForTesting(Mods.COBBLEMON);

        assertThat(PokemonItems.isCobblemon()).isTrue();
        assertThat(PokemonItems.namespace()).isEqualTo("cobblemon");
        assertThat(PokemonItems.FEATHER_BALL.id()).isEqualTo("cobblemon:ancient_feather_ball");
        assertThat(PokemonItems.FEATHER_BALL.isFallback()).isFalse();
        assertThat(PokemonItems.FEATHER_BALL.item()).isEqualTo(Items.SNOWBALL);
        assertThat(PokemonItems.Z_RING.id()).isEqualTo("minecraft:paper");
        assertThat(PokemonItems.Z_RING.isFallback()).isTrue();
        assertThat(PokemonItems.LEEK.id()).isEqualTo("cobblemon:medicinal_leek");
        assertThat(PokemonItems.SHALOUR_SABLE.id()).isEqualTo("minecraft:milk_bucket");
    }

    /**
     * Checks that Pixelmon counts when both mods are installed, and that an item that only Cobblemon has gives the item
     * of Cobblemon.
     */
    @Test
    void withBothModsPixelmonCounts() {
        Mods.activateForTesting(Mods.PIXELMON, Mods.COBBLEMON);

        assertThat(PokemonItems.isPixelmon()).isTrue();
        assertThat(PokemonItems.isCobblemon()).isFalse();
        assertThat(PokemonItems.FEATHER_BALL.id()).isEqualTo("pixelmon:feather_ball");
        assertThat(PokemonItems.LINK_CABLE.id()).isEqualTo("cobblemon:link_cable");
        assertThat(PokemonItems.LINKING_CORD.id()).isEqualTo("pixelmon:linking_cord");
    }

    /**
     * Checks that a mod item that the registry lacks, while the registry has other items of its namespace, gives the
     * fallback and logs one warning.
     */
    @Test
    void aMissingItemOfARegisteredModFallsBackAndWarnsOnce() {
        Mods.activateForTesting(Mods.PIXELMON);
        var renamed = PokemonItem.of("minecraft:renamed_by_an_update", null, "minecraft:stick");

        try (var log = LogCapture.atlantis()) {
            assertThat(renamed.id()).isEqualTo("minecraft:stick");
            assertThat(renamed.isFallback()).isTrue();
            assertThat(renamed.item()).isEqualTo(Items.STICK);
            assertThat(log.events(Level.WARN)).hasSize(1);
        }
    }

    /**
     * Checks that an item whose fallback is not registered gives air, never {@code null}, and logs one warning.
     */
    @Test
    void aFallbackThatIsNotRegisteredGivesAir() {
        var broken = PokemonItem.of("pixelmon:thunder_stone", null, "minecraft:not_an_item");

        try (var log = LogCapture.atlantis()) {
            assertThat(broken.item()).isEqualTo(Items.AIR);
            assertThat(broken.item()).isEqualTo(Items.AIR);
            assertThat(log.events(Level.WARN)).hasSize(1);
        }
    }

    /**
     * Checks that a constant works in a static field and in the default of a config field.
     */
    @Test
    void aConstantWorksInAStaticFieldAndAConfigDefault() {
        var gson = new GsonBuilder().registerTypeAdapter(ConfigurableItemStack.class, new ConfigurableItemStack.TypeAdapter()).create();
        var defaults = gson.fromJson("{}", ConfigWithAnItem.class);

        assertThat(STATIC_FIELD.item()).isEqualTo(Items.LIGHTNING_ROD);
        assertThat(defaults.displayItem.item()).isEqualTo(Items.SNOWBALL);
        assertThat(gson.toJson(defaults)).isEqualTo("{\"displayItem\":\"minecraft:snowball\"}");
    }

    /**
     * Checks that each call gives a new configurable stack and a new item stack.
     */
    @Test
    void eachCallGivesANewStack() {
        var first = PokemonItems.POKE_BALL.configurable();
        var second = PokemonItems.POKE_BALL.configurable();
        var stack = PokemonItems.POKE_BALL.stack();
        stack.setCount(16);

        assertThat(first).isNotSameAs(second).isEqualTo(second);
        assertThat(PokemonItems.POKE_BALL.stack().getCount()).isEqualTo(1);
    }

    /**
     * Checks that a new item refuses IDs that are not valid, and an item without a mod ID.
     */
    @Test
    void ofRefusesBadIds() {
        assertThatThrownBy(() -> PokemonItem.of("Not An Id", null, "minecraft:stick")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PokemonItem.of(null, null, "minecraft:stick")).isInstanceOf(IllegalArgumentException.class);
        assertThat(PokemonItem.of("pixelmon:a", null, "minecraft:stick")).isEqualTo(PokemonItem.of("pixelmon:a", null, "minecraft:stick"));
    }

    /**
     * Checks that {@code all()} holds every constant once, in the order of the source.
     *
     * @throws IllegalAccessException if a field cannot be read
     */
    @Test
    void allHoldsEveryConstantOnce() throws IllegalAccessException {
        var constants = new HashSet<PokemonItem>();
        for (var field : PokemonItems.class.getDeclaredFields()) {
            if (Modifier.isPublic(field.getModifiers()) && field.getType() == PokemonItem.class) {
                constants.add((PokemonItem) field.get(null));
            }
        }

        assertThat(PokemonItems.all()).hasSize(constants.size()).doesNotHaveDuplicates();
        assertThat(new HashSet<>(PokemonItems.all())).isEqualTo(constants);
        assertThat(PokemonItems.all().getFirst()).isEqualTo(PokemonItems.ANCIENT_AZURE_BALL);
    }

    /**
     * Checks that each group holds its own items, in the order of {@code all()}, and no item of another group.
     */
    @Test
    void eachGroupHoldsItsItemsInTheOrderOfTheSource() {
        var groups = List.of(PokemonItems.pokeBalls(), PokemonItems.medicine(), PokemonItems.battleItems(), PokemonItems.gems(),
                PokemonItems.zCrystals(), PokemonItems.berries(), PokemonItems.badges());
        var seen = new HashSet<PokemonItem>();
        for (var group : groups) {
            var inOrder = PokemonItems.all().stream().filter(group::contains).toList();

            assertThat(group).isEqualTo(inOrder);
            assertThat(group).allMatch(seen::add);
        }

        assertThat(groups).extracting(List::size).containsExactly(50, 47, 8, 18, 35, 47, 84);
        assertThat(PokemonItems.medicine()).contains(PokemonItems.POTION, PokemonItems.FRESH_WATER, PokemonItems.REMEDY, PokemonItems.SACRED_ASH)
                .doesNotContain(PokemonItems.RARE_CANDY, PokemonItems.LEEK, PokemonItems.ORAN_BERRY);
        assertThat(PokemonItems.zCrystals()).contains(PokemonItems.ULTRANECROZIUM_Z).allMatch(item -> item.cobblemon() == null);
        assertThat(PokemonItems.pokeBalls().getFirst()).isEqualTo(PokemonItems.ANCIENT_AZURE_BALL);
        assertThatThrownBy(() -> PokemonItems.medicine().add(PokemonItems.RARE_CANDY)).isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * Checks that every fallback is a vanilla item.
     */
    @Test
    void everyFallbackIsAVanillaItem() {
        var wrong = PokemonItems.all().stream()
                .map(PokemonItem::fallback)
                .filter(id -> !id.startsWith("minecraft:") || !BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(id)))
                .toList();

        assertThat(wrong).isEmpty();
    }

    /**
     * A config with an item from a constant as its default.
     */
    static final class ConfigWithAnItem {

        private ConfigurableItemStack displayItem = PokemonItems.POKE_BALL.configurable();
    }
}
