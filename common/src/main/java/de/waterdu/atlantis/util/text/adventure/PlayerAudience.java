package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.identity.Identified;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.permission.PermissionChecker;
import net.kyori.adventure.pointer.Pointers;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.title.TitlePart;
import net.kyori.adventure.util.TriState;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.game.ClientboundClearTitlesPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundOpenBookPacket;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Sends Adventure content to one player. The audience is bound to the UUID of the player, not to a player object.
 * Thus, it stays valid after a respawn or a new login, and it does nothing while the player is offline.
 * <p>
 * Translatable components are translated with {@link net.kyori.adventure.translation.GlobalTranslator} for the client
 * language of the player. Boss bar names are not translated, because all viewers share one boss bar.
 */
public final class PlayerAudience implements Audience, Identified, Sound.Emitter {

    private static final long MILLIS_PER_TICK = 50L;

    private final UUID uuid;
    private final Pointers pointers;

    /**
     * Creates an audience for the player with the UUID.
     *
     * @param uuid the UUID of the player
     */
    PlayerAudience(UUID uuid) {
        this.uuid = uuid;
        this.pointers = Pointers.builder()
                .withStatic(Identity.UUID, uuid)
                .withDynamic(Identity.NAME, this::onlineName)
                .withDynamic(Identity.DISPLAY_NAME, this::onlineDisplayName)
                .withDynamic(Identity.LOCALE, this::onlineLocale)
                .withStatic(PermissionChecker.POINTER, this::permission)
                .build();
    }

    /**
     * Gets the UUID of the player.
     *
     * @return the UUID of the player
     */
    public UUID uuid() {
        return this.uuid;
    }

    /**
     * Gets the player while the player is online.
     *
     * @return the player, or {@code null} if the player is offline
     */
    public @Nullable ServerPlayer player() {
        return ServerUtils.player(this.uuid);
    }

    /**
     * @return the name of the player, or {@code null} if the player is offline
     */
    private @Nullable String onlineName() {
        var player = this.player();
        return player == null ? null : player.getGameProfile().getName();
    }

    /**
     * @return the display name of the player, or {@code null} if the player is offline
     */
    private @Nullable Component onlineDisplayName() {
        var player = this.player();
        return player == null ? null : Adventure.toAdventure(player.getDisplayName());
    }

    /**
     * @return the locale of the player, or {@code null} if the player is offline
     */
    private @Nullable Locale onlineLocale() {
        var player = this.player();
        return player == null ? null : Adventure.locale(player);
    }

    /**
     * Gets the identity of the player.
     *
     * @return the identity with the UUID of the player
     */
    @Override
    public Identity identity() {
        return Identity.identity(this.uuid);
    }

    /**
     * Gets the pointers of the player: the UUID, name, display name, locale and permission checker.
     *
     * @return the pointers
     */
    @Override
    public Pointers pointers() {
        return this.pointers;
    }

    /**
     * Sends a system message.
     *
     * @param message the message
     */
    @Override
    public void sendMessage(Component message) {
        this.ifOnline(player -> player.sendSystemMessage(PlayerAudience.render(player, message)));
    }

    /**
     * Sends a message with a chat type, for example as if a player sent it. The message is not signed. If the chat type
     * is not in the chat type registry, the message is sent as a system message.
     *
     * @param message the message
     * @param boundChatType the chat type with the names of the sender and the target
     */
    @Override
    public void sendMessage(Component message, ChatType.Bound boundChatType) {
        this.ifOnline(player -> {
            var key = ResourceKey.create(Registries.CHAT_TYPE, Adventure.location(boundChatType.type().key()));
            var chatType = player.server.registryAccess().registryOrThrow(Registries.CHAT_TYPE).getHolder(key);
            if (chatType.isEmpty()) {
                player.sendSystemMessage(PlayerAudience.render(player, message));
                return;
            }

            var target = Optional.ofNullable(boundChatType.target()).map(name -> (net.minecraft.network.chat.Component) PlayerAudience.render(player, name));
            var bound = new net.minecraft.network.chat.ChatType.Bound(chatType.get(), PlayerAudience.render(player, boundChatType.name()), target);
            player.connection.send(new ClientboundDisguisedChatPacket(PlayerAudience.render(player, message), bound));
        });
    }

    /**
     * Sends the content of a signed message. The signature is not sent, so the client shows the message as unsigned.
     *
     * @param signedMessage the signed message
     * @param boundChatType the chat type with the names of the sender and the target
     */
    @Override
    public void sendMessage(SignedMessage signedMessage, ChatType.Bound boundChatType) {
        var content = signedMessage.unsignedContent() != null ? signedMessage.unsignedContent() : Component.text(signedMessage.message());
        if (signedMessage.isSystem()) {
            this.sendMessage(content);
        } else {
            this.sendMessage(content, boundChatType);
        }
    }

    /**
     * Shows a message on the action bar.
     *
     * @param message the message
     */
    @Override
    public void sendActionBar(Component message) {
        this.ifOnline(player -> player.sendSystemMessage(PlayerAudience.render(player, message), true));
    }

    /**
     * Sets the header and the footer of the player list.
     *
     * @param header the header
     * @param footer the footer
     */
    @Override
    public void sendPlayerListHeaderAndFooter(Component header, Component footer) {
        this.ifOnline(player -> player.connection.send(new ClientboundTabListPacket(PlayerAudience.render(player, header), PlayerAudience.render(player, footer))));
    }

    /**
     * Sends a part of a title.
     *
     * @param part the part
     * @param value the value of the part
     * @param <T> the type of the value
     * @throws IllegalArgumentException if the part is not one of the parts in {@link TitlePart}
     */
    @Override
    public <T> void sendTitlePart(TitlePart<T> part, T value) {
        if (part != TitlePart.TITLE && part != TitlePart.SUBTITLE && part != TitlePart.TIMES) {
            throw new IllegalArgumentException("Unknown title part: " + part);
        }

        this.ifOnline(player -> {
            if (part == TitlePart.TITLE) {
                player.connection.send(new ClientboundSetTitleTextPacket(PlayerAudience.render(player, (Component) value)));
            } else if (part == TitlePart.SUBTITLE) {
                player.connection.send(new ClientboundSetSubtitleTextPacket(PlayerAudience.render(player, (Component) value)));
            } else {
                var times = (Title.Times) value;
                player.connection.send(new ClientboundSetTitlesAnimationPacket(PlayerAudience.ticks(times.fadeIn()), PlayerAudience.ticks(times.stay()), PlayerAudience.ticks(times.fadeOut())));
            }
        });
    }

    /**
     * Removes the title, but keeps the title times.
     */
    @Override
    public void clearTitle() {
        this.ifOnline(player -> player.connection.send(new ClientboundClearTitlesPacket(false)));
    }

    /**
     * Removes the title and sets the title times back to their defaults.
     */
    @Override
    public void resetTitle() {
        this.ifOnline(player -> player.connection.send(new ClientboundClearTitlesPacket(true)));
    }

    /**
     * Shows a boss bar. The boss bar follows its changes until it is hidden or the player logs out.
     *
     * @param bar the boss bar
     */
    @Override
    public void showBossBar(BossBar bar) {
        this.ifOnline(player -> AdventureBossBars.show(bar, player));
    }

    /**
     * Hides a boss bar.
     *
     * @param bar the boss bar
     */
    @Override
    public void hideBossBar(BossBar bar) {
        AdventureBossBars.hide(bar, this.uuid);
    }

    /**
     * Plays a sound at the position of the player.
     *
     * @param sound the sound
     */
    @Override
    public void playSound(Sound sound) {
        this.ifOnline(player -> this.playSound(player, sound, player.getX(), player.getY(), player.getZ()));
    }

    /**
     * Plays a sound at a position.
     *
     * @param sound the sound
     * @param x the x coordinate
     * @param y the y coordinate
     * @param z the z coordinate
     */
    @Override
    public void playSound(Sound sound, double x, double y, double z) {
        this.ifOnline(player -> this.playSound(player, sound, x, y, z));
    }

    /**
     * Plays a sound that follows an emitter. Nothing plays if the emitter is in another level or offline.
     *
     * @param sound the sound
     * @param emitter {@link Sound.Emitter#self()}, an emitter from {@link Adventure#emitter(Entity)}, a
     *     {@link PlayerAudience}, or an entity that a platform mod made an emitter
     * @throws IllegalArgumentException if the emitter is of another kind
     */
    @Override
    public void playSound(Sound sound, Sound.Emitter emitter) {
        this.ifOnline(player -> {
            var entity = PlayerAudience.entity(player, emitter);
            if (entity != null && entity.level() == player.level()) {
                player.connection.send(new ClientboundSoundEntityPacket(PlayerAudience.sound(sound), PlayerAudience.source(sound), entity, sound.volume(), sound.pitch(), PlayerAudience.seed(player, sound)));
            }
        });
    }

    /**
     * Stops the sounds that match.
     *
     * @param stop the sounds to stop
     */
    @Override
    public void stopSound(SoundStop stop) {
        var sound = stop.sound();
        var source = stop.source();
        this.ifOnline(player -> player.connection.send(new ClientboundStopSoundPacket(
                sound == null ? null : Adventure.location(sound),
                source == null ? null : PlayerAudience.source(source)
        )));
    }

    /**
     * Opens a book. The client gets a written book in the selected slot for a moment, and then the real item again.
     * The title is cut to {@value WrittenBookContent#TITLE_MAX_LENGTH} characters, and pages after
     * {@value WritableBookContent#MAX_PAGES} are left out.
     *
     * @param book the book
     */
    @Override
    public void openBook(Book book) {
        this.ifOnline(player -> {
            var title = PlayerAudience.render(player, book.title()).getString();
            var pages = book.pages().stream()
                    .limit(WritableBookContent.MAX_PAGES)
                    .map(page -> Filterable.passThrough((net.minecraft.network.chat.Component) PlayerAudience.render(player, page)))
                    .toList();
            var content = new WrittenBookContent(
                    Filterable.passThrough(title.length() > WrittenBookContent.TITLE_MAX_LENGTH ? title.substring(0, WrittenBookContent.TITLE_MAX_LENGTH) : title),
                    PlayerAudience.render(player, book.author()).getString(),
                    0,
                    pages,
                    true
            );
            var item = new ItemStack(Items.WRITTEN_BOOK);
            item.set(DataComponents.WRITTEN_BOOK_CONTENT, content);

            var menu = player.inventoryMenu;
            var slot = InventoryMenu.USE_ROW_SLOT_START + player.getInventory().selected;
            player.connection.send(new ClientboundContainerSetSlotPacket(menu.containerId, menu.getStateId(), slot, item));
            player.connection.send(new ClientboundOpenBookPacket(InteractionHand.MAIN_HAND));
            player.connection.send(new ClientboundContainerSetSlotPacket(menu.containerId, menu.getStateId(), slot, menu.getSlot(slot).getItem()));
        });
    }

    /**
     * Sends resource packs. The callback of the request is called on the server thread when the client answers.
     *
     * @param request the request
     */
    @Override
    public void sendResourcePacks(ResourcePackRequest request) {
        this.ifOnline(player -> {
            if (request.replace()) {
                player.connection.send(new ClientboundResourcePackPopPacket(Optional.empty()));
            }

            var prompt = Optional.ofNullable(request.prompt()).map(component -> (net.minecraft.network.chat.Component) PlayerAudience.render(player, component));
            for (var pack : request.packs()) {
                AdventureResourcePacks.track(this.uuid, pack.id(), request.callback());
                player.connection.send(new ClientboundResourcePackPushPacket(pack.id(), pack.uri().toString(), pack.hash(), request.required(), prompt));
            }
        });
    }

    /**
     * Removes resource packs.
     *
     * @param id the ID of the first resource pack
     * @param others the IDs of the other resource packs
     */
    @Override
    public void removeResourcePacks(UUID id, UUID... others) {
        this.ifOnline(player -> {
            player.connection.send(new ClientboundResourcePackPopPacket(Optional.of(id)));
            for (var other : others) {
                player.connection.send(new ClientboundResourcePackPopPacket(Optional.of(other)));
            }
        });
    }

    /**
     * Removes every resource pack that the server sent.
     */
    @Override
    public void clearResourcePacks() {
        this.ifOnline(player -> player.connection.send(new ClientboundResourcePackPopPacket(Optional.empty())));
    }

    /**
     * Checks whether this audience is for the same player.
     *
     * @param obj the object to compare with
     * @return {@code true} if the object is a player audience with the same UUID
     */
    @Override
    public boolean equals(Object obj) {
        return obj instanceof PlayerAudience other && this.uuid.equals(other.uuid);
    }

    /**
     * Gets the hash code of the UUID of the player.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return this.uuid.hashCode();
    }

    /**
     * Describes this audience.
     *
     * @return the class name and the UUID of the player
     */
    @Override
    public String toString() {
        return "PlayerAudience[" + this.uuid + "]";
    }

    /**
     * Runs an action with the player if the player is online.
     *
     * @param action the action
     */
    private void ifOnline(Consumer<ServerPlayer> action) {
        var player = this.player();
        if (player != null) {
            action.accept(player);
        }
    }

    /**
     * Checks a permission node of the player with its known default.
     *
     * @param node the permission node
     * @return the value of the node, or {@link TriState#NOT_SET} if the player is offline
     */
    private TriState permission(String node) {
        var player = this.player();
        if (player == null) {
            return TriState.NOT_SET;
        }
        return TriState.byBoolean(Permissions.check(player, node, Permissions.fallback(node)));
    }

    /**
     * Sends a sound packet at a position.
     *
     * @param player the player
     * @param sound the sound
     * @param x the x coordinate
     * @param y the y coordinate
     * @param z the z coordinate
     */
    private void playSound(ServerPlayer player, Sound sound, double x, double y, double z) {
        player.connection.send(new ClientboundSoundPacket(PlayerAudience.sound(sound), PlayerAudience.source(sound), x, y, z, sound.volume(), sound.pitch(), PlayerAudience.seed(player, sound)));
    }

    /**
     * Translates a component for the player and converts it to a Minecraft component.
     *
     * @param player the player
     * @param component the component
     * @return a new Minecraft component
     */
    private static MutableComponent render(ServerPlayer player, Component component) {
        return Adventure.toNative(Adventure.render(component, Adventure.locale(player)));
    }

    /**
     * Gets the entity of a sound emitter.
     *
     * @param player the player that hears the sound
     * @param emitter the emitter
     * @return the entity, or {@code null} if the emitter is a player audience of an offline player
     * @throws IllegalArgumentException if the emitter is of an unknown kind
     */
    private static @Nullable Entity entity(ServerPlayer player, Sound.Emitter emitter) {
        if (emitter == Sound.Emitter.self()) {
            return player;
        } else if (emitter instanceof EntityEmitter(Entity entity)) {
            return entity;
        } else if (emitter instanceof PlayerAudience audience) {
            return audience.player();
        } else if (emitter instanceof Entity entity) {
            return entity;
        } else {
            throw new IllegalArgumentException("Unknown sound emitter: " + emitter);
        }
    }

    /**
     * Gets the sound event of a sound. A sound that is not in the registry becomes a direct sound event, which plays a
     * sound of a resource pack.
     *
     * @param sound the sound
     * @return the sound event
     */
    private static Holder<SoundEvent> sound(Sound sound) {
        var location = Adventure.location(sound.name());
        return BuiltInRegistries.SOUND_EVENT.getHolder(location)
                .<Holder<SoundEvent>>map(holder -> holder)
                .orElseGet(() -> Holder.direct(SoundEvent.createVariableRangeEvent(location)));
    }

    /**
     * Gets the sound source of a sound.
     *
     * @param sound the sound
     * @return the sound source with the same name
     */
    private static SoundSource source(Sound sound) {
        return PlayerAudience.source(sound.source());
    }

    /**
     * Converts an Adventure sound source to a Minecraft sound source. The enum constants have different names, for
     * example {@code PLAYER} and {@code PLAYERS}, so they are matched by the name that the game uses.
     *
     * @param source the Adventure sound source
     * @return the Minecraft sound source with the same name
     * @throws IllegalArgumentException if no Minecraft sound source has the name
     */
    private static SoundSource source(Sound.Source source) {
        var name = Sound.Source.NAMES.key(source);
        for (var candidate : SoundSource.values()) {
            if (candidate.getName().equals(name)) {
                return candidate;
            }
        }

        throw new IllegalArgumentException("Unknown sound source: " + name);
    }

    /**
     * Gets the seed of a sound.
     *
     * @param player the player that hears the sound
     * @param sound the sound
     * @return the seed of the sound, or a random seed if the sound has none
     */
    private static long seed(ServerPlayer player, Sound sound) {
        return sound.seed().orElseGet(() -> player.getRandom().nextLong());
    }

    /**
     * Converts a duration to ticks.
     *
     * @param duration the duration
     * @return the number of whole ticks in the duration
     */
    private static int ticks(Duration duration) {
        return (int) (duration.toMillis() / PlayerAudience.MILLIS_PER_TICK);
    }
}
