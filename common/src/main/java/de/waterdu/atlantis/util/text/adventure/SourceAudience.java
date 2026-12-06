package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.permission.Permissions;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.permission.PermissionChecker;
import net.kyori.adventure.pointer.Pointers;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.TitlePart;
import net.kyori.adventure.util.TriState;
import net.minecraft.commands.CommandSourceStack;

import java.util.Locale;
import java.util.UUID;

/**
 * Sends Adventure content to a command source. System messages go through the source, so a silent source shows
 * nothing. Other content goes to the player of the source, and is ignored if the source is not a player.
 */
final class SourceAudience implements Audience {

    private final CommandSourceStack source;
    private final Pointers pointers;

    /**
     * Creates an audience for a command source.
     *
     * @param source the command source
     */
    SourceAudience(CommandSourceStack source) {
        this.source = source;
        var entity = source.getEntity();
        this.pointers = Pointers.builder()
                .withStatic(Identity.UUID, entity == null ? null : entity.getUUID())
                .withStatic(Identity.NAME, source.getTextName())
                .withDynamic(Identity.DISPLAY_NAME, () -> Adventure.toAdventure(source.getDisplayName()))
                .withDynamic(Identity.LOCALE, this::locale)
                .withStatic(PermissionChecker.POINTER, node -> TriState.byBoolean(Permissions.check(source, node, Permissions.fallback(node))))
                .build();
    }

    /**
     * Gets the pointers of the source: the UUID of its entity, the name, display name, locale and permission checker.
     *
     * @return the pointers
     */
    @Override
    public Pointers pointers() {
        return this.pointers;
    }

    /**
     * Sends a system message through the source.
     *
     * @param message the message
     */
    @Override
    public void sendMessage(Component message) {
        this.source.sendSystemMessage(Adventure.toNative(Adventure.render(message, this.locale())));
    }

    /**
     * Sends a message with a chat type to the player of the source, or a system message if the source is not a player.
     *
     * @param message the message
     * @param boundChatType the chat type with the names of the sender and the target
     */
    @Override
    public void sendMessage(Component message, ChatType.Bound boundChatType) {
        if (this.source.getPlayer() == null) {
            this.sendMessage(message);
        } else {
            this.target().sendMessage(message, boundChatType);
        }
    }

    /**
     * Sends the content of a signed message to the player of the source, or a system message if the source is not a
     * player.
     *
     * @param signedMessage the signed message
     * @param boundChatType the chat type with the names of the sender and the target
     */
    @Override
    public void sendMessage(SignedMessage signedMessage, ChatType.Bound boundChatType) {
        if (this.source.getPlayer() == null) {
            this.sendMessage(signedMessage.unsignedContent() != null ? signedMessage.unsignedContent() : Component.text(signedMessage.message()));
        } else {
            this.target().sendMessage(signedMessage, boundChatType);
        }
    }

    /**
     * Shows a message on the action bar of the player of the source.
     *
     * @param message the message
     */
    @Override
    public void sendActionBar(Component message) {
        this.target().sendActionBar(message);
    }

    /**
     * Sets the header and the footer of the player list of the player of the source.
     *
     * @param header the header
     * @param footer the footer
     */
    @Override
    public void sendPlayerListHeaderAndFooter(Component header, Component footer) {
        this.target().sendPlayerListHeaderAndFooter(header, footer);
    }

    /**
     * Sends a part of a title to the player of the source.
     *
     * @param part the part
     * @param value the value of the part
     * @param <T> the type of the value
     */
    @Override
    public <T> void sendTitlePart(TitlePart<T> part, T value) {
        this.target().sendTitlePart(part, value);
    }

    /**
     * Removes the title of the player of the source, but keeps the title times.
     */
    @Override
    public void clearTitle() {
        this.target().clearTitle();
    }

    /**
     * Removes the title of the player of the source and sets the title times back to their defaults.
     */
    @Override
    public void resetTitle() {
        this.target().resetTitle();
    }

    /**
     * Shows a boss bar to the player of the source.
     *
     * @param bar the boss bar
     */
    @Override
    public void showBossBar(BossBar bar) {
        this.target().showBossBar(bar);
    }

    /**
     * Hides a boss bar from the player of the source.
     *
     * @param bar the boss bar
     */
    @Override
    public void hideBossBar(BossBar bar) {
        this.target().hideBossBar(bar);
    }

    /**
     * Plays a sound at the position of the player of the source.
     *
     * @param sound the sound
     */
    @Override
    public void playSound(Sound sound) {
        this.target().playSound(sound);
    }

    /**
     * Plays a sound at a position for the player of the source.
     *
     * @param sound the sound
     * @param x the x coordinate
     * @param y the y coordinate
     * @param z the z coordinate
     */
    @Override
    public void playSound(Sound sound, double x, double y, double z) {
        this.target().playSound(sound, x, y, z);
    }

    /**
     * Plays a sound that follows an emitter for the player of the source.
     *
     * @param sound the sound
     * @param emitter the emitter
     */
    @Override
    public void playSound(Sound sound, Sound.Emitter emitter) {
        this.target().playSound(sound, emitter);
    }

    /**
     * Stops the sounds that match for the player of the source.
     *
     * @param stop the sounds to stop
     */
    @Override
    public void stopSound(SoundStop stop) {
        this.target().stopSound(stop);
    }

    /**
     * Opens a book for the player of the source.
     *
     * @param book the book
     */
    @Override
    public void openBook(Book book) {
        this.target().openBook(book);
    }

    /**
     * Sends resource packs to the player of the source.
     *
     * @param request the request
     */
    @Override
    public void sendResourcePacks(ResourcePackRequest request) {
        this.target().sendResourcePacks(request);
    }

    /**
     * Removes resource packs from the player of the source.
     *
     * @param id the ID of the first resource pack
     * @param others the IDs of the other resource packs
     */
    @Override
    public void removeResourcePacks(UUID id, UUID... others) {
        this.target().removeResourcePacks(id, others);
    }

    /**
     * Removes every resource pack that the server sent to the player of the source.
     */
    @Override
    public void clearResourcePacks() {
        this.target().clearResourcePacks();
    }

    /**
     * Describes this audience.
     *
     * @return the class name and the name of the source
     */
    @Override
    public String toString() {
        return "SourceAudience[" + this.source.getTextName() + "]";
    }

    /**
     * Gets the audience of the player of the source.
     *
     * @return the player audience, or {@link Audience#empty()} if the source is not a player
     */
    private Audience target() {
        var player = this.source.getPlayer();
        return player == null ? Audience.empty() : Audiences.player(player);
    }

    /**
     * Gets the locale of the source.
     *
     * @return the locale of the player of the source, or {@link Locale#US} if the source is not a player
     */
    private Locale locale() {
        var player = this.source.getPlayer();
        return player == null ? Locale.US : Adventure.locale(player);
    }
}
