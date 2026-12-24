package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.trident.AddonOwnership;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends of {@code Frames} against the channel checks of NeoForge.
 */
public final class NeoForgeFramesGameTest {

    private static final String LISTENER_OWNER = "atlantis_gametest_frames";

    /**
     * Prevents instantiation.
     */
    private NeoForgeFramesGameTest() {}

    /**
     * Checks that a send does not throw when the client removes the channel between two frames of one unit, as a
     * client can do at any time with {@code minecraft:unregister}. NeoForge refuses the second frame, and the send
     * returns {@code false}.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aChannelRemovedDuringASendDoesNotThrow(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        NetworkRegistry.onMinecraftRegister(connection, Set.of(AtlantisFrame.ID));
        GameTestConnections.sent(player);
        var removed = new AtomicBoolean();
        GameTestWaits.atTheEnd(helper, () -> ListenerEvent.unlistenAll(LISTENER_OWNER));
        AddonOwnership.runAs(LISTENER_OWNER, () -> Mods.modLoader().event(UEvent.INTERCEPT_PACKET).listen(payload -> {
            if (payload.player() == player && payload.packet() instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame && removed.compareAndSet(false, true)) {
                NetworkRegistry.onMinecraftUnregister(connection, Set.of(AtlantisFrame.ID));
            }
            return InteractionResult.PASS;
        }));

        helper.assertTrue(Frames.canSend(player.connection), "the mock player does not have the channel");
        var frame = new byte[] {(byte) FrameKind.SYNC.id()};
        var sent = Frames.send(player.connection, List.of(frame, frame));
        var frames = GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .count();

        helper.assertTrue(removed.get(), "the channel was not removed during the send");
        helper.assertFalse(sent, "the send reported a unit whose second frame was refused");
        helper.assertValueEqual(frames, 1L, "frames sent before the channel was removed");
        helper.succeed();
    }

    /**
     * Checks that NeoForge finds the registries in the ops that read a stack of a client, as the component codec of a mod
     * can ask for them.
     *
     * @param helper the helper of the running test
     * @throws ReflectiveOperationException if the ops cannot be made
     */
    @AtlantisGameTest
    public static void theOpsOfAClientStackGiveTheirRegistries(GameTestHelper helper) throws ReflectiveOperationException {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        var limit = Class.forName("de.waterdu.atlantis.network.internal.decode.UntrustedOps").getDeclaredMethod("limit", RegistryFriendlyByteBuf.class, Class.forName("de.waterdu.atlantis.network.internal.decode.DecodeWork"));
        var work = Class.forName("de.waterdu.atlantis.network.internal.decode.DecodeWork").getDeclaredMethod("unlimited", int.class);
        limit.setAccessible(true);
        work.setAccessible(true);
        var limited = (RegistryFriendlyByteBuf) limit.invoke(null, buffer, work.invoke(null, 0));
        var provider = CommonHooks.extractLookupProvider(limited.registryAccess().createSerializationContext(NbtOps.INSTANCE));

        helper.assertTrue(provider.lookup(Registries.ENCHANTMENT).isPresent(), "the registries of the ops have no enchantments");
        helper.succeed();
    }
}
