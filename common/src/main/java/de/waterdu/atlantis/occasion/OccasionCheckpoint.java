package de.waterdu.atlantis.occasion;

import com.google.gson.TypeAdapter;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The state of an {@link Occasion} of an {@link OccasionType}, from which Atlantis can build the occasion again. It holds
 * only names and data, so it keeps no class of the addon.
 *
 * @param type the key of the type
 * @param uuid the UUID of the occasion
 * @param moment the name of the current moment, or {@code null} if it has none
 * @param momentTick the tick of the current moment
 * @param occasionTick the tick of the occasion
 * @param data the state that the addon gave the occasion
 * @param members the members
 * @param resumed {@code true} if the occasion resumed a short time ago, so that a crash now ends it
 */
record OccasionCheckpoint(
        String type,
        UUID uuid,
        @Nullable String moment,
        long momentTick,
        long occasionTick,
        @JsonAdapter(DataAdapter.class) CompoundTag data,
        List<Member> members,
        boolean resumed
) {

    /**
     * Checks that the required parts are there, because a file can lack them.
     */
    OccasionCheckpoint {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(members, "members");
    }

    /**
     * Sets if the occasion resumed a short time ago.
     *
     * @param resumed {@code true} if a crash now ends the occasion
     * @return the changed checkpoint
     */
    OccasionCheckpoint withResumed(boolean resumed) {
        return new OccasionCheckpoint(this.type, this.uuid, this.moment, this.momentTick, this.occasionTick, this.data, this.members, resumed);
    }

    /**
     * Removes a member.
     *
     * @param reference the member
     * @return the changed checkpoint
     */
    OccasionCheckpoint without(PlayerReference reference) {
        var others = this.members.stream().filter(member -> !member.player().equals(reference)).toList();
        return new OccasionCheckpoint(this.type, this.uuid, this.moment, this.momentTick, this.occasionTick, this.data, others, this.resumed);
    }

    /**
     * Finds a member.
     *
     * @param reference the player
     * @return the member, or {@code null} if the player is none
     */
    @Nullable Member member(PlayerReference reference) {
        for (var member : this.members) {
            if (member.player().equals(reference)) {
                return member;
            }
        }
        return null;
    }

    /**
     * A member of the occasion.
     *
     * @param player the player
     * @param moved {@code true} if the occasion sent the player to the start of a moment
     * @param recovery the recovery position of this member, or {@code null} for the one of the occasion
     */
    record Member(PlayerReference player, boolean moved, @Nullable LevelPosition recovery) {

        /**
         * Checks that the player is there, because a file can lack it.
         */
        Member {
            Objects.requireNonNull(player, "player");
        }
    }

    /**
     * Writes a tag as text in the format of the game (SNBT), which keeps the types of the numbers.
     */
    static final class DataAdapter extends TypeAdapter<CompoundTag> {

        /**
         * Writes the tag.
         *
         * @param out the JSON writer
         * @param value the tag, or {@code null}
         * @throws IOException if the writer fails
         */
        @Override
        public void write(JsonWriter out, @Nullable CompoundTag value) throws IOException {
            out.value(value == null ? null : value.toString());
        }

        /**
         * Reads the tag.
         *
         * @param in the JSON reader
         * @return the tag
         * @throws IOException if the reader fails or the text is not a tag
         */
        @Override
        public CompoundTag read(JsonReader in) throws IOException {
            try {
                return TagParser.parseTag(in.nextString());
            } catch (CommandSyntaxException e) {
                throw new IOException("The data of an occasion is not a valid tag", e);
            }
        }
    }
}
