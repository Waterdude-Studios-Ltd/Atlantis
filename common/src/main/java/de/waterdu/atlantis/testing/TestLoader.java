package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.permission.PermissionDefault;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * The mod loader of {@link TineTesting}: no server, no other mods, a config directory of its own, and the permissions
 * of the test players.
 */
final class TestLoader implements ModLoaderDelegate {

    private final Path configDir;
    private final Function<UUID, TineTesting.@Nullable TestPlayer> players;

    /**
     * Creates the loader.
     *
     * @param configDir the config directory
     * @param players finds the test player of a UUID, or gives {@code null}
     */
    TestLoader(Path configDir, Function<UUID, TineTesting.@Nullable TestPlayer> players) {
        this.configDir = configDir;
        this.players = players;
    }

    @Override
    public UEventBus<?, ?> modEventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    @Override
    public UEventBus<?, ?> eventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    /**
     * @return {@code null}, because no server runs in a unit test
     */
    @Override
    public @Nullable MinecraftServer server() {
        return null;
    }

    @Override
    public Path configDir() {
        return this.configDir;
    }

    @Override
    public Path modsDirectory() {
        return this.configDir.resolve("mods");
    }

    @Override
    public boolean isDedicatedServer() {
        return true;
    }

    /**
     * @param modId the ID of the mod
     * @return {@code true} only for {@code atlantis}
     */
    @Override
    public boolean isModLoaded(String modId) {
        return "atlantis".equals(modId);
    }

    @Override
    public List<ModInfo> mods() {
        return List.of();
    }

    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return false;
    }

    @Override
    public Map<Class<? extends Annotation>, List<String>> scanAnnotatedClasses(Collection<Class<? extends Annotation>> annotations) {
        var result = new HashMap<Class<? extends Annotation>, List<String>>();
        annotations.forEach(annotation -> result.put(annotation, List.of()));
        return result;
    }

    @Override
    @SuppressWarnings("removal")
    public boolean onBlockPlace(ServerPlayer player, BlockPos pos) {
        return true;
    }

    @Override
    public boolean onBlockBreak(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    @Override
    public void afterBlockBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity) {}

    @Override
    public boolean canHarvest(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    @Override
    public boolean onEntityDestroyBlock(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    @Override
    public void onPlayerDestroyItem(ServerPlayer player, ItemStack stack, InteractionHand hand) {}

    /**
     * Checks the node against its default, because the loader has no permission system.
     *
     * @param player the player
     * @param node the permission node
     * @param fallback the default of the node
     * @return the value of the default for the player
     */
    @Override
    public boolean checkPermission(ServerPlayer player, String node, PermissionDefault fallback) {
        return fallback.test(player);
    }

    @Override
    public CompletableFuture<Boolean> checkOfflinePermission(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback) {
        return CompletableFuture.completedFuture(this.checkPermissionWithoutPlayer(uuid, node, fallback));
    }

    /**
     * Checks a node of a test player: the nodes that the player got, else the default of the node at the operator
     * level of the player.
     *
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the default of the node
     * @return {@code true} if the player has the node. {@code false} for a player who is not a test player.
     */
    @Override
    public boolean checkPermissionWithoutPlayer(UUID uuid, String node, PermissionDefault fallback) {
        var player = this.players.apply(uuid);
        return player != null && player.has(node, fallback);
    }

    @Override
    public Map<String, byte[]> readModResources(String path) {
        return Map.of();
    }

    @Override
    public void fireLevelLoad(ServerLevel level) {}

    @Override
    public void fireLevelUnload(ServerLevel level) {}

    @Override
    public void onLevelsChanged(MinecraftServer server) {}

    @Override
    public void reinstateLoaderForcedChunks(ServerLevel level, ForcedChunksSavedData data) {}
}
