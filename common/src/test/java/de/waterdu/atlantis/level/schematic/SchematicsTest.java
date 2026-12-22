package de.waterdu.atlantis.level.schematic;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the history of {@link Schematics} across a stop of the server.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class SchematicsTest {

    /**
     * Checks that a stop of the server forgets the history, and that the undo in the next world skips a history of the
     * old world that is offered late.
     *
     * @param loader the test loader
     */
    @Test
    void theHistoryDoesNotOutliveItsServer(TestModLoader loader) {
        var oldLevel = mock(ServerLevel.class);
        var newLevel = mock(ServerLevel.class);
        when(oldLevel.dimension()).thenReturn(Level.OVERWORLD);
        when(newLevel.dimension()).thenReturn(Level.OVERWORLD);
        var server = MockServers.executingInline();
        when(server.getLevel(Level.OVERWORLD)).thenReturn(oldLevel);
        loader.server(server);
        var history = new SchematicHistory(oldLevel);
        Schematics.offerHistory(history);

        assertThat(Schematics.pollHistory()).isSameAs(history);

        Schematics.offerHistory(history);
        Schematics.onServerStopped();

        assertThat(Schematics.pollHistory()).isNull();

        when(server.getLevel(Level.OVERWORLD)).thenReturn(newLevel);
        Schematics.offerHistory(history);

        assertThat(Schematics.pollHistory()).isNull();
    }
}
