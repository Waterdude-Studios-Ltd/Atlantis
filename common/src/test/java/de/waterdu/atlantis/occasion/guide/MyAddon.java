package de.waterdu.atlantis.occasion.guide;

import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.occasion.Moment;
import de.waterdu.atlantis.occasion.Occasion;
import de.waterdu.atlantis.occasion.OccasionType;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;

import java.time.Duration;

@Addon
public final class MyAddon {

    private static final LevelPosition LOBBY = LevelPosition.of("minecraft:overworld", 0.5, 70, 0.5);
    private static final String KIT = "my_addon.kit";
    private static OccasionType match;

    @Addon.Setup
    static void setup() {
        match = OccasionType.register("my_addon:match", MyAddon::build)
                .onSentBack(MyAddon::takeKit)
                .onAbandoned(MyAddon::abandon);
    }

    static Occasion begin(String arena, ServerPlayer first, ServerPlayer second) {
        var data = new CompoundTag();
        data.putString("arena", arena);
        data.putUUID("first", first.getUUID());
        data.putUUID("second", second.getUUID());
        Fees.take(first.getUUID());
        Fees.take(second.getUUID());

        var occasion = match.start(data);
        occasion.addMembers(first, second);
        occasion.teleportAllToStart();
        occasion.forEachMember(MyAddon::giveKit, null);
        return occasion;
    }

    static void score(Occasion occasion) {
        occasion.data().putInt("score", occasion.data().getInt("score") + 1);
        occasion.checkpoint();
    }

    private static void build(Occasion.Builder builder, CompoundTag data) {
        var arena = data.getString("arena");
        Arenas.reserve(arena);
        builder.recoveryPosition(LOBBY).rejoinWindow(Duration.ofMinutes(3))
                .eventHandler(UEvent.LOG_IN, (event, occasion) -> giveKit((ServerPlayer) event.player()), PlayerEventPayload::player)
                .onPlayerRemoved((member, occasion) -> takeKitIfOnline(member))
                .onComplete(occasion -> {
                    occasion.forEachMember(Rewards::give, null);
                    Arenas.release(arena);
                });
        builder.newMoment("countdown").duration(200).startPosition(Arenas.position(arena))
                .onTick(MyAddon::nextWhenOver)
                .build();
        builder.newMoment("fight").duration(6000).timeout(60_000)
                .onStart(moment -> Arenas.openGates(arena))
                .onResume(moment -> {
                    Arenas.openGates(arena);
                    moment.occasion().forEachMember(MyAddon::giveKit, null);
                })
                .onTick(MyAddon::nextWhenOver)
                .build();
    }

    private static void giveKit(ServerPlayer player) {
        if (player.addTag(KIT)) {
            Kits.give(player);
        }
    }

    private static void takeKit(ServerPlayer player) {
        if (player.removeTag(KIT)) {
            Kits.take(player);
        }
    }

    private static void takeKitIfOnline(PlayerReference member) {
        var player = member.entity();
        if (player != null) {
            takeKit(player);
        }
    }

    private static void nextWhenOver(long tick, Moment moment) {
        if (moment.exceededDuration()) {
            moment.occasion().incrementMoment();
        }
    }

    private static void abandon(OccasionType.Abandoned match) {
        Arenas.release(match.data().getString("arena"));
        Fees.giveBack(match.data().getUUID("first"));
        Fees.giveBack(match.data().getUUID("second"));
    }
}
