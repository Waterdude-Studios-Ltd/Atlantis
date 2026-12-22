package de.waterdu.atlantis.self;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Tests the messages of {@link AtlantisCommand}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisCommandTest {

    /**
     * Checks that a failed async placement is logged and does not report success.
     */
    @Test
    void aFailedPlacementIsReportedAndLogged() {
        try (var log = LogCapture.atlantis()) {
            assertThat(AtlantisCommandTest.report(new IllegalStateException("the level was removed"))).contains("could not be placed").doesNotContain("Schematic placed");
            assertThat(log.events(Level.ERROR)).anySatisfy(event -> assertThat(event.getMessage().getFormattedMessage()).contains("test_schematic"));
        }
    }

    /**
     * Checks that a complete async placement reports success.
     */
    @Test
    void aCompletePlacementReportsSuccess() {
        assertThat(AtlantisCommandTest.report(null)).contains("Schematic placed");
    }

    /**
     * Reports a placement to a command source.
     *
     * @param error the error of the placement, or {@code null}
     * @return the text of the message that the source gets
     */
    private static String report(@Nullable Throwable error) {
        var source = mock(CommandSourceStack.class);
        AtlantisCommand.reportPlacement(source, "test_schematic", error);
        var message = ArgumentCaptor.forClass(Component.class);
        verify(source).sendSystemMessage(message.capture());
        return message.getValue().getString();
    }
}
