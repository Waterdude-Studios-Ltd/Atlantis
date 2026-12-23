package de.waterdu.atlantis.util.text.adventure;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.SectionSigns;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.json.JSONOptions;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.translation.Translator;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.ApiStatus;

import java.lang.reflect.Type;
import java.util.Locale;

/**
 * Converts between Kyori Adventure and Minecraft. Atlantis bundles Adventure on both loaders, so this class works
 * without a platform mod. The conversions go through the JSON format of the running Minecraft version.
 *
 * @see Audiences
 */
public final class Adventure {

    /**
     * The name of the tag around a value that a fill puts into a text. It has no style: it only ends what the value
     * opened, so the look of the value stays inside it.
     */
    @ApiStatus.Internal
    public static final String VALUE_TAG = "atlantis_value";

    /**
     * The name of the tag around the text after a legacy code that a fill read as tags. It ends the look of the code
     * at the next code. With the character of a legacy color code as its argument, such as
     * {@code <atlantis_legacy:b>}, it sets that color and turns the decorations off, as the code does on a client.
     */
    @ApiStatus.Internal
    public static final String LEGACY_TAG = "atlantis_legacy";

    private static final MiniMessage FORMATTING = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.decorations(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.transition(),
                    StandardTags.reset(),
                    StandardTags.font(),
                    StandardTags.newline(),
                    TagResolver.resolver(VALUE_TAG, Tag.styling(style -> {})),
                    TagResolver.resolver(LEGACY_TAG, (arguments, context) -> Adventure.legacyCode(arguments.hasNext() ? arguments.pop().value() : ""))
            ))
            .build();

    private Adventure() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the tag of a legacy color code, for {@link #LEGACY_TAG}.
     *
     * @param code the character of the code, such as {@code b}, or an empty string
     * @return a tag with the color of the code and every decoration off, or a tag without a style if the character is
     *     not a color code
     */
    private static Tag legacyCode(String code) {
        var formatting = code.length() == 1 ? ChatFormatting.getByCode(code.charAt(0)) : null;
        if (formatting == null || !formatting.isColor() || formatting.getColor() == null) {
            return Tag.styling(style -> {});
        }

        var color = NamedTextColor.namedColor(formatting.getColor());
        return Tag.styling(style -> {
            style.color(color);
            for (var decoration : TextDecoration.values()) {
                style.decoration(decoration, false);
            }
        });
    }

    /**
     * Gets the MiniMessage instance with the default tags.
     *
     * @return the MiniMessage instance
     */
    public static MiniMessage miniMessage() {
        return MiniMessage.miniMessage();
    }

    /**
     * Gets the MiniMessage instance that knows only the formatting tags: colors, decorations, {@code gradient},
     * {@code rainbow}, {@code transition}, {@code reset}, {@code font} and {@code newline}. Other tags, such as
     * {@code click} and {@code hover}, stay text. {@link de.waterdu.atlantis.util.text.Text} uses it, so text that
     * players can change cannot add events.
     *
     * @return the MiniMessage instance with the formatting tags
     */
    public static MiniMessage formatting() {
        return Adventure.FORMATTING;
    }

    /**
     * Parses a MiniMessage string, for example {@code <red>Hello <bold>world</bold>}. A legacy code with {@code §}, such
     * as {@code §c}, becomes a style. In the value of an event, such as a command, it stays as it is. A code with
     * {@code &} is text.
     *
     * @param miniMessage the MiniMessage string
     * @return the Adventure component
     */
    public static net.kyori.adventure.text.Component parse(String miniMessage) {
        if (miniMessage.indexOf(LegacyComponentSerializer.SECTION_CHAR) < 0) {
            return MiniMessage.miniMessage().deserialize(miniMessage);
        }

        var hidden = MiniMessage.miniMessage().deserialize(SectionSigns.hide(miniMessage));
        var json = SectionSigns.show(Serializer.GSON.serialize(hidden));
        return Adventure.expandLegacyCodes(Serializer.GSON.deserialize(json));
    }

    /**
     * Parses a MiniMessage string to a Minecraft component.
     *
     * @param miniMessage the MiniMessage string
     * @return a new Minecraft component
     */
    public static MutableComponent compile(String miniMessage) {
        return Adventure.toNative(Adventure.parse(miniMessage));
    }

    /**
     * Writes a component as a MiniMessage string.
     *
     * @param component the component to write
     * @return the MiniMessage string
     */
    public static String serialize(ComponentLike component) {
        return MiniMessage.miniMessage().serialize(component.asComponent());
    }

    /**
     * Gets the text of a component without styling.
     *
     * @param component the component to read
     * @return the plain text
     */
    public static String plain(ComponentLike component) {
        return PlainTextComponentSerializer.plainText().serialize(component.asComponent());
    }

    /**
     * Converts an Adventure component to a Minecraft component. Hover items and other values that use registries are
     * read with the registries of the running server. If the conversion fails, the result is the plain text.
     *
     * @param component the Adventure component
     * @return a new Minecraft component
     */
    public static MutableComponent toNative(ComponentLike component) {
        var adventure = component.asComponent();
        var json = Serializer.GSON.serializeToTree(adventure);
        return ComponentSerialization.CODEC.parse(Adventure.ops(), json)
                .resultOrPartial(error -> AtlantisLogger.warn("Could not convert an Adventure component: {}", error))
                .map(Adventure::mutable)
                .orElseGet(() -> Component.literal(Adventure.plain(adventure)));
    }

    /**
     * Converts a Minecraft component to an Adventure component. Legacy codes in the text, such as {@code §c}, become
     * styles. If the conversion fails, the result is the plain text.
     *
     * @param component the Minecraft component
     * @return the Adventure component
     */
    public static net.kyori.adventure.text.Component toAdventure(Component component) {
        return ComponentSerialization.CODEC.encodeStart(Adventure.ops(), component)
                .resultOrPartial(error -> AtlantisLogger.warn("Could not convert a Minecraft component: {}", error))
                .map(Serializer.GSON::deserializeFromTree)
                .map(Adventure::expandLegacyCodes)
                .orElseGet(() -> net.kyori.adventure.text.Component.text(component.getString()));
    }

    /**
     * Converts a resource location to an Adventure key.
     *
     * @param location the resource location
     * @return the key with the same namespace and path
     */
    public static Key key(ResourceLocation location) {
        return Key.key(location.getNamespace(), location.getPath());
    }

    /**
     * Converts an Adventure key to a resource location.
     *
     * @param key the key
     * @return the resource location with the same namespace and value
     */
    public static ResourceLocation location(Key key) {
        return ResourceLocation.fromNamespaceAndPath(key.namespace(), key.value());
    }

    /**
     * Makes a sound emitter for an entity. Sounds that an audience plays from it follow the entity.
     *
     * @param entity the entity that emits the sound
     * @return the emitter
     * @see net.kyori.adventure.audience.Audience#playSound(Sound, Sound.Emitter)
     */
    public static Sound.Emitter emitter(Entity entity) {
        return new EntityEmitter(entity);
    }

    /**
     * Gets the locale of the client language of a player.
     *
     * @param player the player
     * @return the locale, or {@link Locale#US} if the language is not a valid locale
     */
    public static Locale locale(ServerPlayer player) {
        var locale = Translator.parseLocale(player.clientInformation().language());
        return locale == null ? Locale.US : locale;
    }

    /**
     * Translates the translatable parts of a component with the translators in {@link GlobalTranslator}.
     *
     * @param component the component to translate
     * @param locale the locale to translate to
     * @return the translated component
     */
    public static net.kyori.adventure.text.Component render(net.kyori.adventure.text.Component component, Locale locale) {
        return GlobalTranslator.render(component, locale);
    }

    /**
     * Gets the operations that write and read JSON with the registries of the running server. Without a mod loader,
     * for example in unit tests, the registries are empty.
     *
     * @return the JSON operations
     */
    @ApiStatus.Internal
    public static DynamicOps<JsonElement> ops() {
        var registries = Mods.isDelegatePresent(ModLoaderDelegate.class) ? ServerUtils.registryAccess() : RegistryAccess.EMPTY;
        return registries.createSerializationContext(JsonOps.INSTANCE);
    }

    /**
     * Replaces the legacy codes in the text of a component and its children with styles. A text with codes becomes an
     * empty text with the style of the original text, so that the parsed parts and the children keep that style.
     *
     * @param component the Adventure component
     * @return the component without legacy codes, or the same component if it has none
     */
    private static net.kyori.adventure.text.Component expandLegacyCodes(net.kyori.adventure.text.Component component) {
        var children = component.children().stream().map(Adventure::expandLegacyCodes).toList();
        if (component instanceof TextComponent text && text.content().indexOf(LegacyComponentSerializer.SECTION_CHAR) >= 0) {
            return net.kyori.adventure.text.Component.text()
                    .style(text.style())
                    .append(LegacyComponentSerializer.legacySection().deserialize(text.content()))
                    .append(children)
                    .build();
        }
        return component.children(children);
    }

    /**
     * Gets a component as a mutable component.
     *
     * @param component the component
     * @return the component if it is mutable, otherwise a copy
     */
    private static MutableComponent mutable(Component component) {
        return component instanceof MutableComponent mutable ? mutable : component.copy();
    }

    /**
     * Holds the JSON serializer, which is created on first use because it reads the data version of the game.
     */
    private static final class Serializer {

        private static final GsonComponentSerializer GSON = GsonComponentSerializer.builder()
                .options(JSONOptions.byDataVersion().at(SharedConstants.getCurrentVersion().getDataVersion().getVersion()))
                .build();

        private Serializer() {
            ExceptionUtils.throwCannotInstantiateClassException();
        }
    }

    /**
     * Stores an Adventure component in a config as a MiniMessage string.
     */
    public static final class ComponentTypeAdapter implements JsonSerializer<net.kyori.adventure.text.Component>, JsonDeserializer<net.kyori.adventure.text.Component> {

        /**
         * Reads a component from a MiniMessage string.
         *
         * @param json the JSON string
         * @param typeOfT the type to read
         * @param context the deserialization context
         * @return the component
         */
        @Override
        public net.kyori.adventure.text.Component deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return Adventure.parse(json.getAsString());
        }

        /**
         * Writes a component as a MiniMessage string.
         *
         * @param src the component to write
         * @param typeOfSrc the type to write
         * @param context the serialization context
         * @return a JSON string
         */
        @Override
        public JsonElement serialize(net.kyori.adventure.text.Component src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(Adventure.serialize(src));
        }
    }
}
