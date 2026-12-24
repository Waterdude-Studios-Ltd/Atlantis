package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.time.TimeUtils;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Builds the occasions of an {@link OccasionType} again from their checkpoints, after a start of the server or a teardown
 * of the addon. After a start, an occasion waits for its members, who stay at the recovery position meanwhile, and for the
 * level of its start position. After a teardown, it resumes at the next tick. An occasion that cannot resume ends.
 */
final class OccasionResumes {

    static final long DEFAULT_WINDOW_TICKS = 2400L;
    private static final List<Pending> PENDING = new CopyOnWriteArrayList<>();

    private OccasionResumes() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds an occasion from the last run of the server.
     *
     * @param checkpoint the checkpoint
     */
    static void add(OccasionCheckpoint checkpoint) {
        PENDING.add(new Pending(checkpoint, false));
    }

    /**
     * Keeps an occasion of an addon that is torn down, so that it resumes at the next tick if the type is registered again by
     * then. An occasion that waits goes on to wait then.
     *
     * @param occasion the occasion
     */
    static void discard(Occasion occasion) {
        var waiting = OccasionResumes.of(occasion);
        if (waiting == null) {
            var pending = new Pending(occasion.snapshot(), true);
            occasion.forEachMember(player -> pending.places.put(PlayerReference.get(player), player.level().dimension()), null);
            PENDING.add(pending);
            return;
        }

        waiting.checkpoint = occasion.snapshot();
        waiting.occasion = null;
        waiting.tornDown = true;
    }

    /**
     * Forgets every occasion that waits.
     */
    static void clear() {
        PENDING.clear();
    }

    /**
     * Builds the occasions whose type is registered, then resumes or ends the ones that do not have to wait longer. A callback
     * of one occasion can end the wait of another one, which is then passed over.
     */
    static void tick() {
        OccasionResumes.build();

        for (var pending : PENDING) {
            if (pending.occasion != null && PENDING.contains(pending)) {
                OccasionResumes.check(pending, pending.occasion);
            }

            pending.waited++;
        }
    }

    /**
     * Builds each occasion that is not built yet and whose type is registered. If the type is not registered, the occasion ends
     * at once after a teardown, and at the end of the default time after a start of the server.
     */
    static void build() {
        for (var pending : PENDING) {
            if (pending.occasion != null) {
                continue;
            }

            if (pending.checkpoint.resumed() && !pending.tornDown) {
                OccasionResumes.end(pending, "the server crashed a short time after it resumed");
                continue;
            }

            var type = OccasionType.find(pending.checkpoint.type());
            if (type != null) {
                OccasionResumes.build(pending, type);
            } else if (pending.tornDown || pending.waited >= DEFAULT_WINDOW_TICKS) {
                OccasionResumes.end(pending, "its type is not registered");
            }
        }
    }

    /**
     * Builds an occasion. After a start of the server, the file holds {@code resumed} while the factory runs, so that a factory
     * that stops the server does not run at each start. A member who got a place in another occasion meanwhile, for example from
     * the setup of a reload, leaves this one.
     *
     * @param pending the occasion
     * @param type its type
     */
    private static void build(Pending pending, OccasionType type) {
        var checkpoint = pending.checkpoint;
        if (!pending.tornDown) {
            pending.checkpoint = checkpoint.withResumed(true);
            OccasionCheckpoints.write();
            pending.checkpoint = checkpoint;
        }

        Occasion occasion;
        String problem;
        try {
            occasion = type.build(checkpoint.uuid(), checkpoint.data().copy());
            problem = pending.isUnfinishedStart(occasion) ? "the server stopped while it started" : occasion.restore(checkpoint);
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.error("The factory of the occasion type " + type + " failed", e);
            OccasionResumes.end(pending, "its factory failed");
            return;
        }

        if (problem != null) {
            OccasionResumes.end(pending, problem);
            return;
        }

        pending.occasion = occasion;
        type.run(() -> OccasionManager.add(occasion));
        occasion.forEachMember(member -> {
            if (OccasionManager.hasPlace(member)) {
                OccasionResumes.leave(member);
            } else {
                OccasionManager.addPlayerIfFree(member, occasion);
            }
        });
        OccasionCheckpoints.write();
    }

    /**
     * Resumes an occasion if all its members are back and the level of its start position is loaded. At the end of the time,
     * one member is enough. Else the occasion ends then.
     *
     * @param pending the occasion that waits
     * @param occasion the occasion
     */
    private static void check(Pending pending, Occasion occasion) {
        var late = pending.waited >= occasion.rejoinTicks();
        if (occasion.memberCount() == 0 && !pending.checkpoint.members().isEmpty()) {
            OccasionResumes.end(pending, "it has no members any more");
            return;
        }

        if (pending.waitsForMembers && !occasion.allMembersBack() && !(late && occasion.anyMemberOnline())) {
            if (late) {
                OccasionResumes.end(pending, "none of its members came back in time");
            }

            return;
        }

        if (!occasion.startAcceptsPlayers()) {
            pending.waitsForMembers = true;
            pending.places.clear();
            if (late) {
                OccasionResumes.end(pending, "the level of its start position is not loaded");
            }

            return;
        }

        OccasionResumes.resume(pending, occasion);
    }

    /**
     * Resumes an occasion. If its {@code onResume} throws, the occasion ends, and its members go back as after a teardown. If
     * it completed the occasion before, the members are back already and nothing is abandoned. A repeating occasion then goes on.
     *
     * @param pending the occasion that waits
     * @param occasion the occasion
     */
    private static void resume(Pending pending, Occasion occasion) {
        OccasionResumes.release(pending, occasion);
        OccasionCheckpoints.write();
        var completions = occasion.completions();

        try {
            occasion.type().run(() -> {
                occasion.resume(pending.places);
                return null;
            });
        } catch (RuntimeException | LinkageError e) {
            AtlantisLogger.error("The onResume callback of an occasion of the type " + occasion.type() + " failed", e);
            if (occasion.completions() != completions) {
                return;
            }

            var checkpoint = occasion.snapshot();
            OccasionManager.sendBackLater(occasion);
            OccasionManager.drop(occasion);
            OccasionResumes.abandon(checkpoint, "its onResume failed");
        }
    }

    /**
     * Ends the wait of an occasion whose moment the addon changes itself. It then runs without {@code onResume}.
     *
     * @param occasion the occasion that waits
     */
    static void release(Occasion occasion) {
        var pending = OccasionResumes.of(occasion);
        if (pending != null) {
            OccasionResumes.release(pending, occasion);
        }
    }

    /**
     * Ends the wait of an occasion, so that it ticks and gets events again. If it waited after a start of the server, a crash in
     * the next time ends it for good.
     *
     * @param pending the occasion that waits
     * @param occasion the occasion
     */
    private static void release(Pending pending, Occasion occasion) {
        PENDING.remove(pending);
        occasion.release(pending.fromStart || pending.checkpoint.resumed());
    }

    /**
     * Ends an occasion that cannot resume. Its members stay at the recovery position, or go there at their next login or, after
     * a teardown, in this tick.
     *
     * @param pending the occasion
     * @param reason why it cannot resume, for the log
     */
    private static void end(Pending pending, String reason) {
        PENDING.remove(pending);
        var occasion = pending.occasion;
        var checkpoint = occasion == null ? pending.checkpoint : occasion.snapshot();
        if (occasion != null) {
            OccasionManager.drop(occasion);
        }

        pending.marks.forEach(OccasionManager::sentBack);
        OccasionResumes.abandon(checkpoint, reason);
    }

    /**
     * Removes the checkpoint of an occasion that is gone, tells the reason in the log, tells the members, and calls
     * {@link OccasionType#onAbandoned}. The file has no checkpoint before the callback runs, so it runs once.
     *
     * @param checkpoint the last checkpoint
     * @param reason why the occasion ended
     */
    private static void abandon(OccasionCheckpoint checkpoint, String reason) {
        OccasionCheckpoints.write();
        AtlantisLogger.warn("The occasion {} of the type {} cannot continue, because {}. Its members go back.", checkpoint.uuid(), checkpoint.type(), reason);

        var members = checkpoint.members().stream().map(OccasionCheckpoint.Member::player).toList();
        for (var member : members) {
            member.send(Strings.Occasion.Ended.warning());
        }

        var type = OccasionType.find(checkpoint.type());
        if (type != null) {
            type.abandoned(new OccasionType.Abandoned(checkpoint.data(), members, checkpoint.moment()));
        }
    }

    /**
     * Brings a player who is a member of an occasion that waits to the recovery position, and tells them how long it waits. A
     * player who was not in the arena at their last save stays where they are, and so does one who came back before. A player
     * who comes from another occasion goes to the recovery position of that one, because the one that waits can be a queue
     * without a recovery position.
     *
     * @param reference the online player
     * @param loaded the mark from the player data, or {@code null} if it has none
     * @param removed the recovery position of an occasion that the player was removed from while offline, or {@code null}
     * @return {@code true} if the player is a member of an occasion that waits
     */
    static boolean welcome(PlayerReference reference, @Nullable OccasionMark loaded, @Nullable LevelPosition removed) {
        var pending = OccasionResumes.find(reference, loaded);
        if (pending == null) {
            return false;
        }

        if (removed != null) {
            OccasionRecovery.restore(reference, removed);
        } else if (loaded != null && !loaded.recovered()) {
            OccasionRecovery.restore(reference, pending.recoveryPosition(reference, loaded));
        }

        if (loaded != null && pending.isFrom(loaded)) {
            pending.marks.put(reference, loaded.asRecovered());
        } else if (loaded != null) {
            OccasionManager.sentBack(reference, loaded);
        }

        var occasion = pending.occasion;
        if (occasion == null || !occasion.allMembersBack()) {
            var time = TimeUtils.mmssForTicks(Math.max(0, (occasion == null ? DEFAULT_WINDOW_TICKS : occasion.rejoinTicks()) - pending.waited));
            reference.send(Strings.Occasion.Waiting.prefixed(Placeholders.TIME.with(time[0] + ":" + time[1])));
        }

        return true;
    }

    /**
     * Gets the mark that a player came with to an occasion that waits. The player still has what the occasion gave them, so
     * each save keeps the mark.
     *
     * @param reference the player
     * @return the mark, or {@code null} if there is none
     */
    static @Nullable OccasionMark mark(PlayerReference reference) {
        for (var pending : PENDING) {
            var mark = pending.marks.get(reference);
            if (mark != null) {
                return mark;
            }
        }
        return null;
    }

    /**
     * Forgets the mark of a member whom the addon removes from an occasion while it waits. The {@code onPlayerRemoved} of the
     * addon takes back what the occasion gave them.
     *
     * @param occasion the occasion
     * @param reference the member
     */
    static void forgetMark(Occasion occasion, PlayerReference reference) {
        var pending = OccasionResumes.of(occasion);
        if (pending != null) {
            pending.marks.remove(reference);
        }
    }

    /**
     * Takes a player who gets a place in another occasion out of each occasion that waits and would move them away again. An
     * occasion that waits and does not move them, such as a queue, keeps them.
     *
     * @param reference the player
     */
    static void leave(PlayerReference reference) {
        for (var pending : PENDING) {
            var occasion = pending.occasion;
            var member = pending.checkpoint.member(reference);
            var place = occasion == null ? member != null && member.moved() : occasion.isMember(reference) && occasion.hasPlaceFor(reference);
            if (!place) {
                continue;
            }

            if (occasion == null) {
                pending.checkpoint = pending.checkpoint.without(reference);
            } else {
                occasion.forget(reference);
            }

            if (occasion == null) {
                OccasionCheckpoints.markDirty();
            } else {
                occasion.checkpoint();
            }

            var mark = pending.marks.remove(reference);
            if (mark != null) {
                OccasionManager.sentBack(reference, mark);
            }
        }
    }

    /**
     * Adds the checkpoints of the occasions that wait.
     *
     * @param checkpoints the list to add to
     */
    static void collectCheckpoints(List<OccasionCheckpoint> checkpoints) {
        for (var pending : PENDING) {
            checkpoints.add(pending.occasion == null ? pending.checkpoint : pending.occasion.snapshot());
        }
    }

    /**
     * Adds a copy of the data of each occasion of a type that is not built yet.
     *
     * @param type the key of the type
     * @param data the list to add to
     */
    static void collectData(String type, List<CompoundTag> data) {
        for (var pending : PENDING) {
            if (pending.occasion == null && type.equals(pending.checkpoint.type())) {
                data.add(pending.checkpoint.data().copy());
            }
        }
    }

    /**
     * Finds the occasion that waits for a player. The one of the mark comes first.
     *
     * @param reference the player
     * @param loaded the mark of the player, or {@code null}
     * @return the occasion that waits, or {@code null} if none does
     */
    private static @Nullable Pending find(PlayerReference reference, @Nullable OccasionMark loaded) {
        Pending found = null;
        for (var pending : PENDING) {
            if (!pending.has(reference)) {
                continue;
            }

            if (loaded != null && pending.isFrom(loaded)) {
                return pending;
            }

            found = found == null ? pending : found;
        }
        return found;
    }

    /**
     * Finds the entry of an occasion that waits.
     *
     * @param occasion the occasion
     * @return the entry, or {@code null} if the occasion does not wait
     */
    private static @Nullable Pending of(Occasion occasion) {
        for (var pending : PENDING) {
            if (pending.occasion == occasion) {
                return pending;
            }
        }
        return null;
    }

    /**
     * An occasion that is not resumed yet.
     */
    private static final class Pending {

        private final Map<PlayerReference, OccasionMark> marks = new ConcurrentHashMap<>();
        private final Map<PlayerReference, ResourceKey<Level>> places = new HashMap<>();
        private final boolean fromStart;
        private OccasionCheckpoint checkpoint;
        private volatile @Nullable Occasion occasion;
        private boolean tornDown;
        private boolean waitsForMembers;
        private long waited;

        /**
         * Creates an entry for an occasion that is not built.
         *
         * @param checkpoint the checkpoint
         * @param tornDown {@code true} after a teardown of the addon, {@code false} after a start of the server
         */
        private Pending(OccasionCheckpoint checkpoint, boolean tornDown) {
            this.checkpoint = checkpoint;
            this.fromStart = !tornDown;
            this.tornDown = tornDown;
            this.waitsForMembers = !tornDown;
        }

        /**
         * Checks if a player is a member.
         *
         * @param reference the player
         * @return {@code true} if the player is a member
         */
        private boolean has(PlayerReference reference) {
            return this.occasion == null ? this.checkpoint.member(reference) != null : this.occasion.isMember(reference);
        }

        /**
         * Checks if the last run of the server ended in the tick in which the occasion started, before it had members. The
         * checkpoint at the end of that tick has a higher tick. A repeating occasion starts its ticks again, so it does not
         * count.
         *
         * @param built the occasion that the factory just built
         * @return {@code true} if the start did not finish
         */
        private boolean isUnfinishedStart(Occasion built) {
            return !this.tornDown && !built.repeats() && this.checkpoint.occasionTick() == 0 && this.checkpoint.members().isEmpty();
        }

        /**
         * Checks if a mark is from this occasion.
         *
         * @param mark the mark
         * @return {@code true} if it has the UUID of this occasion
         */
        private boolean isFrom(OccasionMark mark) {
            return this.checkpoint.uuid().equals(mark.occasion());
        }

        /**
         * Gets the position where a member waits.
         *
         * @param reference the member
         * @param loaded the mark of the member
         * @return the recovery position of this occasion if the mark is from it and it is built, else the one of the mark, or the
         *     world spawn
         */
        private LevelPosition recoveryPosition(PlayerReference reference, OccasionMark loaded) {
            if (this.occasion != null && this.isFrom(loaded)) {
                return this.occasion.recoveryPosition(reference);
            }
            return loaded.recovery() != null ? loaded.recovery() : ServerUtils.spawnPoint();
        }
    }
}
