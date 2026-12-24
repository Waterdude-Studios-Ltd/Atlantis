package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UParty;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.PokemonItems;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the party, the PC and the Poké Ball item of the Pokémon mod of the tests, as a page of an addon uses them.
 */
class AddonTestingPokemonTest {

    /**
     * Starts each test without a mod loader and with the Pokémon mod of the tests.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
        AddonTesting.pokemon();
    }

    /**
     * Removes the mod loader, so that the other tests of Atlantis start as before.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that the named Pokémon items give their fallbacks in the unit test of an addon, where no Pokémon mod is
     * installed.
     */
    @Test
    void pokemonItemsGiveTheirFallbacks() {
        assertThat(PokemonItems.THUNDER_STONE.isFallback()).isTrue();
        assertThat(PokemonItems.THUNDER_STONE.id()).isEqualTo("minecraft:lightning_rod");
        assertThat(PokemonItems.THUNDER_STONE.item()).isEqualTo(Items.LIGHTNING_ROD);
        assertThat(PokemonItems.REVIVE.configurable().newStack().getItem()).isEqualTo(Items.TOTEM_OF_UNDYING);
    }

    /**
     * Checks that a team page builds for a player with an empty party: each slot shows the Poké Ball item.
     */
    @Test
    void aTeamPageShowsAPokeBallForEachEmptySlot() {
        var owner = AddonTesting.player();
        var buttons = AddonTesting.buttons(new TeamPage(owner), owner);

        assertThat(buttons).hasSize(UParty.SIZE);
        assertThat(buttons).allSatisfy(button -> assertThat(button.item().getItem()).isEqualTo(Mods.<PokemonDelegate>pokemon().pokeBallItem("poke_ball").getItem()));
        assertThat(buttons.getFirst().item().isEmpty()).isFalse();
    }

    /**
     * Checks that a team page shows the Pokémon that the test put in the party of the player, and a Poké Ball for each
     * empty slot.
     */
    @Test
    void aTeamPageShowsThePartyOfThePlayer() {
        var owner = AddonTesting.player();
        AddonTesting.pokemon().party(owner, AddonTestingPokemonTest.pokemon("Pikachu"));
        var buttons = AddonTesting.buttons(new TeamPage(owner), AddonTesting.player());

        assertThat(TextUtils.plain(buttons.getFirst().name())).isEqualTo("Pikachu");
        assertThat(buttons.getFirst().item().getItem()).isEqualTo(Items.YELLOW_WOOL);
        assertThat(buttons.subList(1, UParty.SIZE)).allSatisfy(button -> assertThat(button.item().getItem()).isEqualTo(Items.SNOWBALL));
        assertThat(AddonTesting.buttons(new TeamPage(AddonTesting.player()), owner)).as("the party of another player").allSatisfy(button -> assertThat(button.item().getItem()).isEqualTo(Items.SNOWBALL));
    }

    /**
     * Checks that the party and the PC change as on a server: a Pokémon given to a full party goes to the PC, a
     * Pokémon is found in either, and each call of {@link AddonTesting#pokemon()} empties them.
     */
    @Test
    void thePartyAndThePcChangeAsOnAServer() {
        var owner = AddonTesting.player();
        var party = new UPokemon<?>[UParty.SIZE];
        for (var i = 0; i < party.length; i++) {
            party[i] = AddonTestingPokemonTest.pokemon("Member" + i);
        }

        var boxed = AddonTestingPokemonTest.pokemon("Boxed");
        var given = AddonTestingPokemonTest.pokemon("Given");
        AddonTesting.pokemon().party(owner, party).pc(owner, boxed);
        PokemonDelegate pokemon = Mods.pokemon();

        assertThat(pokemon.give(owner, given)).isTrue();
        assertThat(List.<Object>copyOf(pokemon.party(owner).all())).containsExactly((Object[]) party);
        assertThat(List.<Object>copyOf(pokemon.pc(owner).all())).containsExactly(boxed, given);
        assertThat(pokemon.pc(owner).get(0, 1)).isSameAs(given);
        assertThat(pokemon.find(owner, given.uuid())).isSameAs(given);

        pokemon.party(owner).swap(0, 5);
        assertThat(pokemon.party(owner).get(0)).isSameAs(party[5]);
        assertThat(pokemon.party(owner).remove(party[1])).isTrue();
        assertThat(pokemon.party(owner).hasSpace()).isTrue();
        assertThatThrownBy(() -> AddonTesting.pokemon().party(owner, AddonTestingPokemonTest.pokemon("A"), party[0], party[1], party[2], party[3], party[4], party[5])).isInstanceOf(IllegalArgumentException.class);

        AddonTesting.pokemon();
        assertThat(Mods.<PokemonDelegate>pokemon().party(owner).isEmpty()).isTrue();
        assertThat(Mods.<PokemonDelegate>pokemon().pc(owner).isEmpty()).isTrue();
    }

    /**
     * Makes a Pokémon of a test: a mock with a UUID, a name and a yellow wool item.
     *
     * @param name the name of the Pokémon
     * @return the Pokémon
     */
    private static UPokemon<?> pokemon(String name) {
        UPokemon<?> pokemon = mock(UPokemon.class);
        var uuid = UUID.randomUUID();
        when(pokemon.uuid()).thenReturn(uuid);
        when(pokemon.displayName()).thenReturn(Component.literal(name));
        when(pokemon.toItem()).thenAnswer(invocation -> new ItemStack(Items.YELLOW_WOOL));
        return pokemon;
    }

    /**
     * A page that shows the party of a player: each Pokémon as its item, and a Poké Ball for each empty slot.
     */
    private static final class TeamPage implements Page {

        private final PlayerReference owner;

        /**
         * Creates the page.
         *
         * @param owner the player whose party the page shows
         */
        private TeamPage(PlayerReference owner) {
            this.owner = owner;
        }

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().title("Team").rows(1).build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            PokemonDelegate pokemon = Mods.pokemon();
            var party = pokemon.party(this.owner);
            for (var slot = 0; slot < UParty.SIZE; slot++) {
                var member = party.get(slot);
                if (member == null) {
                    buttons.collect(Button.builder().name("Empty").item(pokemon.pokeBallItem("poke_ball")).index(slot));
                } else {
                    buttons.collect(Button.builder().name(TextUtils.escape(member.displayName().getString())).item(member.toItem()).index(slot));
                }
            }
        }
    }

    /**
     * Checks that a Pokémon that is set to another slot of a party moves, as on a Pokémon mod.
     */
    @Test
    void setMovesAPokemonOfTheSameStorage() {
        var slots = new TestSlots(3);
        UPokemon<?> first = mock(UPokemon.class);
        UPokemon<?> second = mock(UPokemon.class);
        slots.fill(first, second);

        assertThat((Object) slots.set(0, second)).isSameAs(first);
        assertThat((Object) slots.get(1)).isNull();
        slots.set(1, first);
        slots.swap(0, 1);
        slots.swap(1, 2);

        assertThat((Object) slots.get(0)).isSameAs(first);
        assertThat((Object) slots.get(1)).isNull();
        assertThat((Object) slots.get(2)).isSameAs(second);
    }
}
