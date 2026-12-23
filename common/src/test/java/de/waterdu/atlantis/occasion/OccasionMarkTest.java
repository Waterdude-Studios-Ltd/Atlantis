package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests how the mark of an occasion is written into the data of a player and read again.
 */
@MinecraftBootstrapped
class OccasionMarkTest {

    private static final LevelPosition LOBBY = LevelPosition.of("example:lobby", 10.5, -70, 1.0E7, 12.5F, -90F);

    /**
     * Checks that a mark reads as it was written, with and without a UUID, a type and a position.
     */
    @Test
    void aMarkReadsAsItWasWritten() {
        for (var mark : new OccasionMark[]{new OccasionMark(UUID.randomUUID(), LOBBY), new OccasionMark(UUID.randomUUID(), null), new OccasionMark(null, LOBBY), new OccasionMark(UUID.randomUUID(), "example:match", LOBBY, false), new OccasionMark(UUID.randomUUID(), "example:match", LOBBY, true)}) {
            var data = new CompoundTag();
            mark.write(data);

            assertThat(OccasionMark.read(data)).isEqualTo(mark);
        }
    }

    /**
     * Checks that the mark is one tag of its own, so that the other data of the player stays.
     */
    @Test
    void theOtherDataStays() {
        var data = new CompoundTag();
        data.putInt("XpLevel", 7);

        new OccasionMark(UUID.randomUUID(), LOBBY).write(data);

        assertThat(data.getAllKeys()).containsExactlyInAnyOrder("XpLevel", OccasionMark.KEY);
        assertThat(data.getInt("XpLevel")).isEqualTo(7);
    }

    /**
     * Checks that data without a mark, or with another type of tag under its name, has none.
     */
    @Test
    void dataWithoutAMarkHasNone() {
        var other = new CompoundTag();
        other.putString(OccasionMark.KEY, "text");

        assertThat(OccasionMark.read(null)).isNull();
        assertThat(OccasionMark.read(new CompoundTag())).isNull();
        assertThat(OccasionMark.read(other)).isNull();
    }

    /**
     * Checks that a mark whose position is not valid still counts, without the position.
     */
    @Test
    void aPositionThatIsNotValidCountsAsNone() {
        var occasion = UUID.randomUUID();
        var badLevel = new CompoundTag();
        new OccasionMark(occasion, LOBBY).write(badLevel);
        badLevel.getCompound(OccasionMark.KEY).getCompound("recovery").putString("level", "Not A Level");
        var badNumber = new CompoundTag();
        new OccasionMark(occasion, LOBBY).write(badNumber);
        badNumber.getCompound(OccasionMark.KEY).getCompound("recovery").putDouble("y", Double.NaN);

        assertThat(OccasionMark.read(badLevel)).isEqualTo(new OccasionMark(occasion, null));
        assertThat(OccasionMark.read(badNumber)).isEqualTo(new OccasionMark(occasion, null));
        for (var rotation : new String[]{"xRot", "yRot"}) {
            var badRotation = new CompoundTag();
            new OccasionMark(occasion, LOBBY).write(badRotation);
            badRotation.getCompound(OccasionMark.KEY).getCompound("recovery").putFloat(rotation, Float.POSITIVE_INFINITY);

            assertThat(OccasionMark.read(badRotation)).as(rotation).isEqualTo(new OccasionMark(occasion, null));
        }
    }

    /**
     * Checks that an error while the mark is read gives no mark, because the error would make the data of the player
     * invalid at each login.
     */
    @Test
    void anErrorGivesNoMark() {
        var data = mock(CompoundTag.class);
        when(data.contains(OccasionMark.KEY, Tag.TAG_COMPOUND)).thenReturn(true);
        when(data.getCompound(OccasionMark.KEY)).thenThrow(new IllegalStateException("broken data"));

        assertThat(OccasionMark.read(data)).isNull();
    }
}
