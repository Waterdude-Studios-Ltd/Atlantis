package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Tells that an occasion moved a player, and where the player goes when the occasion does not run any more. Each save of
 * the player data of a member holds it in the tag {@value #KEY}, next to the position of the player. Thus, the mark and
 * the position are always from the same moment, also after a crash of the server. Minecraft without Atlantis ignores the
 * tag.
 *
 * @param occasion the UUID of the occasion, or {@code null} if it is not known
 * @param type the key of the {@link OccasionType} of the occasion, or {@code null} if it has none
 * @param recovery the recovery position that was set for the member or the occasion, or {@code null} for the world spawn
 * @param recovered {@code true} if the player already went to the recovery position and only waits for the occasion, so that
 *     the position in the save is not in the arena
 */
@ApiStatus.Internal
public record OccasionMark(@Nullable UUID occasion, @Nullable String type, @Nullable LevelPosition recovery, boolean recovered) {

    /**
     * The name of the tag in the player data.
     */
    public static final String KEY = "AtlantisOccasion";

    private static final String OCCASION = "occasion";
    private static final String TYPE = "type";
    private static final String RECOVERY = "recovery";
    private static final String RECOVERED = "recovered";
    private static final String LEVEL = "level";
    private static final String X = "x";
    private static final String Y = "y";
    private static final String Z = "z";
    private static final String X_ROT = "xRot";
    private static final String Y_ROT = "yRot";

    /**
     * Creates a mark of an occasion without a type.
     *
     * @param occasion the UUID of the occasion, or {@code null} if it is not known
     * @param recovery the recovery position that was set, or {@code null} for the world spawn
     */
    public OccasionMark(@Nullable UUID occasion, @Nullable LevelPosition recovery) {
        this(occasion, null, recovery, false);
    }

    /**
     * @return this mark for a player who went to the recovery position
     */
    OccasionMark asRecovered() {
        return new OccasionMark(this.occasion, this.type, this.recovery, true);
    }

    /**
     * Reads the mark from the data of a player. A recovery position with a level ID, a coordinate or a rotation that is not
     * valid counts as none, so that the player still leaves the arena. An error is logged and gives no mark, so that it never
     * makes the data of the player invalid.
     *
     * @param data the saved data of the player, or {@code null}
     * @return the mark, or {@code null} if the data has none
     */
    public static @Nullable OccasionMark read(@Nullable CompoundTag data) {
        try {
            if (data == null || !data.contains(KEY, Tag.TAG_COMPOUND)) {
                return null;
            }

            var tag = data.getCompound(KEY);
            var occasion = tag.hasUUID(OCCASION) ? tag.getUUID(OCCASION) : null;
            var type = tag.contains(TYPE, Tag.TAG_STRING) ? tag.getString(TYPE) : null;
            var recovery = tag.contains(RECOVERY, Tag.TAG_COMPOUND) ? OccasionMark.readPosition(tag.getCompound(RECOVERY)) : null;
            return new OccasionMark(occasion, type, recovery, tag.getBoolean(RECOVERED));
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to read the occasion in the data of a player", e);
            return null;
        }
    }

    /**
     * Writes the mark into the data of a player.
     *
     * @param data the data of the player
     */
    public void write(CompoundTag data) {
        var tag = new CompoundTag();
        if (this.occasion != null) {
            tag.putUUID(OCCASION, this.occasion);
        }

        if (this.type != null) {
            tag.putString(TYPE, this.type);
        }

        if (this.recovery != null) {
            tag.put(RECOVERY, OccasionMark.writePosition(this.recovery));
        }

        if (this.recovered) {
            tag.putBoolean(RECOVERED, true);
        }

        data.put(KEY, tag);
    }

    /**
     * Reads a recovery position.
     *
     * @param tag the tag of the position
     * @return the position, or {@code null} if the level ID, a coordinate or a rotation is not valid
     */
    private static @Nullable LevelPosition readPosition(CompoundTag tag) {
        var level = tag.getString(LEVEL);
        var x = tag.getDouble(X);
        var y = tag.getDouble(Y);
        var z = tag.getDouble(Z);
        var xRot = tag.getFloat(X_ROT);
        var yRot = tag.getFloat(Y_ROT);
        var validLevel = !level.isEmpty() && ResourceLocation.tryParse(level) != null;
        var validPlace = Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(xRot) && Float.isFinite(yRot);
        if (!validLevel || !validPlace) {
            AtlantisLogger.warn("The recovery position {} in the data of a player is not valid, the world spawn is used", tag);
            return null;
        }

        return LevelPosition.of(level, x, y, z, xRot, yRot);
    }

    /**
     * Writes a recovery position.
     *
     * @param position the position
     * @return the tag of the position
     */
    private static CompoundTag writePosition(LevelPosition position) {
        var tag = new CompoundTag();
        tag.putString(LEVEL, position.levelKey().location().toString());
        tag.putDouble(X, position.x());
        tag.putDouble(Y, position.y());
        tag.putDouble(Z, position.z());
        tag.putFloat(X_ROT, position.xRot());
        tag.putFloat(Y_ROT, position.yRot());
        return tag;
    }
}
