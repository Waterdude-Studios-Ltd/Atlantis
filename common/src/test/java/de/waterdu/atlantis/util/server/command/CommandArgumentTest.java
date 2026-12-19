package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.java.UUIDUtils;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the named argument of {@link CommandArgument}, and {@link CommandFailure}.
 */
@MinecraftBootstrapped
class CommandArgumentTest {

    private static final Map<String, Integer> GYMS = CommandArgumentTest.gyms();

    private static final CommandArgument<Integer> GYM = CommandArgument.named("gym", () -> GYMS, input -> Tags.RED + "No gym " + input + "!");

    /**
     * @return the test gyms by their names, which hold tags, color codes and spaces
     */
    private static Map<String, Integer> gyms() {
        var gyms = new LinkedHashMap<String, Integer>();
        gyms.put("<gold>Rock Gym", 1);
        gyms.put("&bWater   Gym", 2);
        gyms.put("Mr. Mime's <bold>Stage", 3);
        return gyms;
    }

    /**
     * Checks that a key is plain text in lower case, with {@code _} for spaces and without characters that a word
     * cannot hold.
     */
    @Test
    void keyIsAPlainLowerCaseWord() {
        assertThat(CommandArgument.key("<gold>Rock Gym")).isEqualTo("rock_gym");
        assertThat(CommandArgument.key("&bWater   Gym")).isEqualTo("water_gym");
        assertThat(CommandArgument.key("Mr. Mime's <bold>Stage")).isEqualTo("mr._mimes_stage");
    }

    /**
     * Checks that the player argument reads a UUID with dashes and without them, in any case, as the same player, and
     * does not read a word of 32 letters that are not hex digits as a UUID.
     */
    @Test
    void aPlayerIsFoundByAUuidWithOrWithoutDashes() {
        var uuid = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

        assertThat(CommandArgument.uuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")).isEqualTo(uuid);
        assertThat(CommandArgument.uuid("069a79f444e94726a5befca90e38aaf5")).isEqualTo(uuid);
        assertThat(CommandArgument.uuid("069A79F444E94726A5BEFCA90E38AAF5")).isEqualTo(uuid);
        assertThatThrownBy(() -> UUIDUtils.fromString("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
                .as("not a UUID, so the argument looks for a name")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that the named argument matches a name without case, and with {@code _} for spaces.
     *
     * @throws CommandSyntaxException if the command fails
     */
    @Test
    void namedArgumentMatchesWithoutCase() throws CommandSyntaxException {
        var found = new ArrayList<Integer>();
        var dispatcher = CommandArgumentTest.dispatcher(found);

        dispatcher.execute("test Rock_GYM", null);
        dispatcher.execute("test water_gym", null);
        dispatcher.execute("test mr._mimes_stage", null);

        assertThat(found).containsExactly(1, 2, 3);
    }

    /**
     * Checks that an unknown name throws a {@link CommandFailure} with the message of the addon, and that text that a
     * word cannot hold does not parse.
     */
    @Test
    void unknownNameThrowsTheMessageOfTheAddon() {
        var dispatcher = CommandArgumentTest.dispatcher(new ArrayList<>());

        assertThatThrownBy(() -> dispatcher.execute("test <b>", null)).isInstanceOf(CommandSyntaxException.class).isNotInstanceOf(CommandFailure.class);
        assertThatThrownBy(() -> dispatcher.execute("test nothing", null))
                .isInstanceOfSatisfying(CommandFailure.class, failure -> assertThat(failure.message()).isEqualTo("<red>No gym nothing!"));
    }

    /**
     * Checks that the named argument suggests the keys that start with the typed text.
     */
    @Test
    void namedArgumentSuggestsKeys() {
        var dispatcher = CommandArgumentTest.dispatcher(new ArrayList<>());

        var all = dispatcher.getCompletionSuggestions(dispatcher.parse("test ", null)).join().getList().stream().map(Suggestion::getText).toList();
        var some = dispatcher.getCompletionSuggestions(dispatcher.parse("test WA", null)).join().getList().stream().map(Suggestion::getText).toList();

        assertThat(all).containsExactlyInAnyOrder("rock_gym", "water_gym", "mr._mimes_stage");
        assertThat(some).containsExactly("water_gym");
    }

    /**
     * Creates a dispatcher with the command {@code test <gym>}, which adds the value of the gym to the list.
     *
     * @param found the list that gets the values
     * @return the dispatcher
     */
    private static CommandDispatcher<CommandSourceStack> dispatcher(List<Integer> found) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("test").then(GYM.node().executes(context -> {
            found.add(GYM.get(context));
            return 1;
        })));
        return dispatcher;
    }
}
