package de.waterdu.atlantis.occasion;

import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * Atlantis implements this on every {@code ServerPlayer}. It keeps the mark from the loaded data of a player until the
 * login uses it. A player object that never logs in, such as one that a mod makes to edit the data of an offline player,
 * saves the mark again as it was.
 */
@ApiStatus.Internal
public interface OccasionMarkHolder {

    /**
     * @return the mark that was loaded and that no login used yet, or {@code null} if there is none
     */
    @Nullable OccasionMark atlantis$loadedOccasionMark();

    /**
     * Sets the mark that waits for the login.
     *
     * @param mark the mark, or {@code null} for none
     */
    void atlantis$loadedOccasionMark(@Nullable OccasionMark mark);
}
