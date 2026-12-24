package de.waterdu.atlantis.client;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.client.event.UClientEvent;
import de.waterdu.atlantis.client.keybind.KeyBinding;
import de.waterdu.atlantis.mixin.fabric.MixinFabricKeyMapping;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.Map;
import java.util.function.Consumer;

/**
 * The {@link ClientDelegate} of Fabric. {@link AtlantisFabricClient} installs it. The behavior is in the default
 * methods of {@link ClientDelegate}; this class only connects what Fabric needs.
 */
public final class FabricClientDelegate implements ClientDelegate {

    /**
     * Creates the delegate.
     */
    public FabricClientDelegate() {
        super();
    }

    /**
     * Connects the client events of {@link UClientEvent} to the events of Fabric API. Checked against Fabric API
     * 0.116.17:
     * <ul>
     *     <li>{@link ClientTickEvents#START_CLIENT_TICK} and {@link ClientTickEvents#END_CLIENT_TICK}, at the head and
     *     the tail of {@code Minecraft.tick}</li>
     *     <li>{@link HudRenderCallback#EVENT}, at the tail of {@code Gui.render}</li>
     *     <li>{@link WorldRenderEvents#END}, at the return of {@code LevelRenderer.renderLevel}, with the matrices
     *     that the game gave to that method; not {@link WorldRenderEvents#LAST}, which fires inside it, with the camera
     *     rotation still on the model-view stack of {@code RenderSystem}</li>
     *     <li>{@link ClientPlayConnectionEvents#JOIN}, at the end of {@code ClientPacketListener.handleLogin}</li>
     *     <li>one reload listener for the client resources</li>
     * </ul>
     * The mixins {@code MixinFabricMinecraftSetScreen} and {@code MixinFabricMinecraftDisconnect} fire
     * {@link UClientEvent#SCREEN_OPEN} and {@link UClientEvent#LEAVE_SERVER}, because Fabric API has no event at the
     * same points.
     */
    void listen() {
        ClientTickEvents.START_CLIENT_TICK.register(this::onClientTickPre);
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTickPost);
        HudRenderCallback.EVENT.register(this::onRenderHud);
        WorldRenderEvents.END.register(context -> this.onRenderLevel(context.camera(), context.tickCounter(), context.positionMatrix(), context.projectionMatrix()));
        ClientPlayConnectionEvents.JOIN.register((connection, sender, minecraft) -> {
            var player = minecraft.player;
            if (player != null) {
                this.onJoinServer(connection, player);
            }
        });
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(new ReloadListener(this));
    }

    /**
     * Creates the mapping of the key binding and registers it at once with {@link KeyBindingHelper}, which also adds
     * its category to the sort order of the Controls screen. Checked against Fabric API 0.116.17: the helper throws
     * once the options of the game exist; the {@code @Addon.Client} methods run in {@code onInitializeClient}, on the
     * client main thread, before the options exist. Fabric API adds the mapping to the options at the start of
     * {@code Options.load}, so the game reads its key from {@code options.txt}.
     *
     * @param binding the key binding
     * @throws IllegalStateException if the helper refuses the binding, for example because another mod has a binding
     *     with the same name. The game then keeps no mapping of the binding.
     */
    @Override
    public void registerKeyMapping(KeyBinding binding) {
        FabricClientDelegate.register(binding, KeyBindingHelper::registerKeyBinding, MixinFabricKeyMapping.atlantis$all());
    }

    /**
     * Creates the mapping of a key binding and registers it. The constructor of {@link KeyMapping} adds the mapping to
     * the maps of the game, so a failure of the registration takes it out again and puts the mapping back that had the
     * name before.
     *
     * @param binding the key binding
     * @param registrar registers the mapping
     * @param all the mappings of the game, by name
     * @throws IllegalStateException if the registration fails
     */
    static void register(KeyBinding binding, Consumer<KeyMapping> registrar, Map<String, KeyMapping> all) {
        var name = binding.mappingName();
        var previous = all.get(name);
        try {
            registrar.accept(binding.createMapping());
        } catch (RuntimeException e) {
            if (previous == null) {
                all.remove(name);
            } else {
                all.put(name, previous);
            }

            KeyMapping.resetMapping();
            throw new IllegalStateException("Addon " + binding.addonId() + " cannot register the key binding " + name + ": " + e.getMessage(), e);
        }
    }

    /**
     * Emits {@link UClientEvent#RESOURCES_RELOADED} in the apply phase of each reload of the client resources, on the
     * client main thread.
     *
     * @param delegate the delegate that emits the event
     */
    private record ReloadListener(ClientDelegate delegate) implements SimpleSynchronousResourceReloadListener {

        private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(Atlantis.ID, "client_events");

        /**
         * @return the ID of this reload listener
         */
        @Override
        public ResourceLocation getFabricId() {
            return ID;
        }

        /**
         * Emits the event.
         *
         * @param resourceManager the resource manager with the new resources
         */
        @Override
        public void onResourceManagerReload(ResourceManager resourceManager) {
            this.delegate.onResourcesReloaded(resourceManager);
        }
    }
}
