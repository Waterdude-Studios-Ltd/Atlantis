package de.waterdu.atlantis.util.item;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.util.java.collection.ArrayUtils;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import org.jspecify.annotations.Nullable;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Valid examples:
 * - minecraft:diamond
 * - minecraft:diamond count:3 damage:1 enchantment:knockback-3 glow {components}
 * - minecraft:diamond x3 #1 {components}
 * - minecraft:diamond 5
 * - minecraft:diamond {components}
 * - #sprite Pikachu gender:male shiny #end glow {components}
 * - #pokeball master_ball #end 10
 */
public class ConfigurableItemStack {

    private static final Pattern COUNT_WORD = Pattern.compile("x?\\d+");
    private static final Pattern DAMAGE_WORD = Pattern.compile("#\\d+");

    private final String string;

    private volatile @Nullable Parsed parsed = null;
    private volatile @Nullable Item item = null;
    private volatile @Nullable Block block = null;

    /**
     * Creates a stack from its string. The string is parsed on the first call to {@link #stack()}.
     *
     * @param string the item string
     */
    protected ConfigurableItemStack(String string) {
        this.string = string;
    }

    /**
     * Creates a stack of air.
     *
     * @return the new stack
     */
    public static ConfigurableItemStack empty() {
        return ConfigurableItemStack.of(Items.AIR);
    }

    /**
     * Creates a stack from an item string.
     *
     * @param string the item string, in the format that the class description shows
     * @return the new stack
     */
    public static ConfigurableItemStack of(String string) {
        return new ConfigurableItemStack(string);
    }

    /**
     * Creates a stack of the item with the ID.
     *
     * @param resourceLocation the ID of the item
     * @return the new stack
     */
    public static ConfigurableItemStack of(ResourceLocation resourceLocation) {
        return new ConfigurableItemStack(resourceLocation.toString());
    }

    /**
     * Creates a stack of the item of the block of the block state.
     *
     * @param blockState the block state
     * @return the new stack
     */
    public static ConfigurableItemStack of(BlockState blockState) {
        return ConfigurableItemStack.of(blockState.getBlock());
    }

    /**
     * Creates a stack of the item of the block.
     *
     * @param block the block
     * @return the new stack
     */
    public static ConfigurableItemStack of(Block block) {
        return ConfigurableItemStack.of(block.asItem());
    }

    /**
     * Creates a stack of the item.
     *
     * @param item the item
     * @return the new stack
     */
    public static ConfigurableItemStack of(Item item) {
        return ConfigurableItemStack.of(item.id().toString());
    }

    /**
     * Creates a stack of the item of {@code like}.
     *
     * @param like the item or block
     * @return the new stack
     */
    public static ConfigurableItemStack of(ItemLike like) {
        return ConfigurableItemStack.of(like.asItem());
    }

    /**
     * Creates a stack from an item stack. The string holds the item ID, the count if it is more than 1, the damage
     * if the stack is damaged, and the changes to the default components as a tag. A removed default component is
     * written as {@code !} followed by its ID.
     *
     * @param stack the item stack
     * @return the new stack
     */
    public static ConfigurableItemStack of(ItemStack stack) {
        StringBuilder builder = new StringBuilder();
        builder.append(stack.getItem().id());

        if (stack.getCount() > 1) {
            builder.append(" ").append("count:").append(stack.getCount());
        }

        if (stack.isDamaged()) {
            builder.append(" ").append("damage:").append(stack.getDamageValue());
        }

        var patch = stack.getComponentsPatch();
        if (!patch.isEmpty()) {
            builder.append(" ").append(DataComponentEncoder.TAG.encodePatch(patch).toString());
        }

        return ConfigurableItemStack.of(builder.toString());
    }

    /**
     * Creates a stack with the same string as {@code stack}. The new stack parses the string again.
     *
     * @param stack the stack to copy
     * @return the new stack
     */
    public static ConfigurableItemStack of(ConfigurableItemStack stack) {
        return ConfigurableItemStack.of(stack.string);
    }

    /**
     * @return the string that this stack was created from
     */
    public String originalString() {
        return this.string;
    }

    /**
     * Creates a stack with the same string as this stack.
     *
     * @return the new stack
     */
    public ConfigurableItemStack copy() {
        return ConfigurableItemStack.of(this);
    }

    /**
     * Parses the string on the first call and caches the result for the registries of the running server. When the
     * registries change, for example in the next singleplayer world, the string is parsed again. The stack is built
     * fully before it is cached, so other threads never see it half built. Unknown items become air, and a word that
     * fails is logged and skipped.
     *
     * @return the cached stack. Do not change it. Use {@link #newStack()} to get a copy.
     */
    public ItemStack stack() {
        var registries = ServerUtils.registryAccess();
        var current = this.parsed;
        if (current == null || current.registries() != registries) {
            current = new Parsed(this.build(), registries);
            this.parsed = current;
        }
        return current.stack();
    }

    /**
     * Builds a new stack from the string.
     *
     * @return the new stack
     */
    private ItemStack build() {
        var full = Settings.get().getParsedItemStack(this.string);
        var args = ConfigurableItemStack.splitWords(full);
        if (args.length == 0) {
            return new ItemStack(Items.AIR);
        }

        ItemStack stack;
        var words = args;
        int start;
        var preprocessor = Preprocessor.get(args);
        if (preprocessor != null) {
            try {
                var result = preprocessor.execute(full, args);
                stack = result.getA();
                words = result.getB();
                start = 0;
            } catch (RuntimeException e) {
                AtlantisLogger.error("Failed to apply the item directive {} of '{}': {}", args[0], this.string, e.toString());
                return new ItemStack(Items.AIR);
            }
        } else if (Preprocessor.isDirective(args[0])) {
            AtlantisLogger.warn("No loaded mod provides the '{}' item directive, using air for '{}'", args[0], this.string);
            stack = new ItemStack(Items.AIR);
            start = Preprocessor.directiveEnd(args);
        } else {
            stack = new ItemStack(Objects.requireNonNullElse(ItemUtils.item(args[0]), Items.AIR));
            start = 1;
        }

        for (var i = start; i < words.length; i++) {
            this.apply(stack, words[i]);
        }

        return stack;
    }

    /**
     * Splits an item string into words at spaces. A component block in braces is one word, also when it has spaces,
     * and braces in quoted text do not count. A block that follows the item ID with no space is a word of its own.
     *
     * @param string the item string
     * @return the words, without empty words
     */
    static String[] splitWords(String string) {
        var words = new ArrayList<String>();
        var word = new StringBuilder();
        var depth = 0;
        var quote = (char) 0;
        var escaped = false;
        for (var i = 0; i < string.length(); i++) {
            var c = string.charAt(i);
            if (depth > 0) {
                word.append(c);

                if (quote != 0) {
                    if (escaped) {
                        escaped = false;
                    } else if (c == '\\') {
                        escaped = true;
                    } else if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}' && --depth == 0) {
                    words.add(word.toString());
                    word.setLength(0);
                }

                continue;
            }

            if (c == ' ') {
                if (!word.isEmpty()) {
                    words.add(word.toString());
                    word.setLength(0);
                }

                continue;
            }

            if (c == '{' && (word.isEmpty() || words.isEmpty())) {
                if (!word.isEmpty()) {
                    words.add(word.toString());
                    word.setLength(0);
                }

                depth = 1;
            }

            word.append(c);
        }

        if (!word.isEmpty()) {
            words.add(word.toString());
        }

        return words.toArray(new String[0]);
    }

    /**
     * Applies one word to the stack. A word in braces is applied as a component patch. {@code x3} and {@code 3} set
     * the count, {@code #1} sets the damage, and all other words go to the {@link Processor} with the key before the
     * first colon, also words that start with {@code x} or {@code #} but are not a count or a damage, such as
     * {@code x_offset:5}. A word that fails is logged and skipped.
     *
     * @param stack the stack to change
     * @param word the word
     */
    private void apply(ItemStack stack, String word) {
        try {
            if (word.startsWith("{")) {
                stack.applyComponents(DataComponentEncoder.TAG.decodePatch(TagParser.parseTag(word)));
            } else if (COUNT_WORD.matcher(word).matches()) {
                Processor.COUNT.execute(new String[]{Processor.COUNT_IDENTIFIER, word.startsWith("x") ? word.substring(1) : word}, stack);
            } else if (DAMAGE_WORD.matcher(word).matches()) {
                Processor.DAMAGE.execute(new String[]{Processor.DAMAGE_IDENTIFIER, word.substring(1)}, stack);
            } else {
                Processor.getAndExecute(Processor.split(word), stack);
            }
        } catch (CommandSyntaxException | RuntimeException e) {
            AtlantisLogger.warn("Skipped '{}' of the item string '{}': {}", word, this.string, e.getMessage());
        }
    }

    /**
     * Holds a parsed stack and the registries it was parsed with.
     *
     * @param stack the parsed stack
     * @param registries the registries of the server when the stack was parsed
     */
    private record Parsed(ItemStack stack, RegistryAccess registries) {}

    /**
     * Gets the item of the stack and caches it.
     *
     * @return the item
     */
    public Item item() {
        if (this.item == null) {
            this.item = this.stack().getItem();
        }
        return this.item;
    }

    /**
     * Gets the block of the item and caches it.
     *
     * @return the block, or air if the item is not a block item
     */
    public Block block() {
        if (this.block == null) {
            this.block = Block.byItem(this.item());
        }
        return this.block;
    }

    /**
     * Creates a copy of the cached stack. A copy of an empty stack is a new empty stack, not the shared
     * {@link ItemStack#EMPTY} that {@link ItemStack#copy()} gives, so the caller can change it.
     *
     * @return the copy
     */
    public ItemStack newStack() {
        var copy = this.stack().copy();
        return copy == ItemStack.EMPTY ? new ItemStack(Items.AIR) : copy;
    }

    /**
     * Creates a copy of the cached stack with a different count. See {@link #newStack()}.
     *
     * @param count the count of the copy
     * @return the copy
     */
    public ItemStack newStack(int count) {
        var newStack = this.newStack();
        newStack.setCount(count);
        return newStack;
    }

    /**
     * Adds a new stack to the inventory of the player.
     * See {@link ItemUtils#giveOrElse(Player, ItemStack, Consumer)}.
     *
     * @param player the player that gets the stack
     * @param orElse gets the part of the stack that does not fit
     * @return {@code true} if the inventory takes the full stack
     */
    public boolean giveOrElse(Player player, Consumer<ItemStack> orElse) {
        return ItemUtils.giveOrElse(player, this, orElse);
    }

    /**
     * Drops a new stack at the position, with no owner.
     * See {@link ItemUtils#drop(ItemStack, LevelPosition, Player, Consumer)}.
     *
     * @param position the position to drop the stack at
     * @param modifier runs for each entity before it spawns
     * @return the item entities, or an empty list if the stack is empty
     */
    public List<ItemEntity> drop(LevelPosition position, Consumer<ItemEntity> modifier) {
        return ItemUtils.drop(this, position, modifier);
    }

    /**
     * Drops a new stack at the position.
     * See {@link ItemUtils#drop(ItemStack, LevelPosition, Player, Consumer)}.
     *
     * @param position the position to drop the stack at
     * @param owner the thrower of the item, or {@code null} for no owner
     * @param modifier runs for each entity before it spawns
     * @return the item entities, or an empty list if the stack is empty
     */
    public List<ItemEntity> drop(LevelPosition position, @Nullable Player owner, Consumer<ItemEntity> modifier) {
        return ItemUtils.drop(this, position, owner, modifier);
    }

    /**
     * Adds a new stack to the inventory of the player and drops the part that does not fit.
     * See {@link ItemUtils#giveOrDrop(Player, ItemStack, Consumer, Consumer)}.
     *
     * @param player the player that gets the stack
     * @return {@code true} if the inventory takes the full stack
     */
    public boolean giveOrDrop(Player player) {
        return ItemUtils.giveOrDrop(player, this);
    }

    /**
     * Adds a new stack to the inventory of the player and drops the part that does not fit.
     * See {@link ItemUtils#giveOrDrop(Player, ItemStack, Consumer, Consumer)}.
     *
     * @param player the player that gets the stack
     * @param onGive runs if the inventory takes the full stack
     * @param onDrop runs for each item entity that is dropped
     * @return {@code true} if the inventory takes the full stack
     */
    public boolean giveOrDrop(Player player, Consumer<ItemStack> onGive, Consumer<ItemEntity> onDrop) {
        return ItemUtils.giveOrDrop(player, this, onGive, onDrop);
    }

    /**
     * @param obj a {@link ConfigurableItemStack}, an {@link Item}, an {@link ItemStack} or a {@link String}. A stack
     *     matches by item, count and components. A string matches the original string, ignoring case.
     * @return {@code false} for all other types
     */
    public boolean matches(Object obj) {
        if (this.equals(obj)) {
            return true;
        } else if (obj instanceof Item) {
            return this.item().equals(obj);
        } else if ((obj instanceof ItemStack other)) {
            return ItemStack.matches(this.stack(), other);
        } else if (obj instanceof String str) {
            return this.string.equalsIgnoreCase(str) || this.toString().equalsIgnoreCase(str);
        } else {
            return false;
        }
    }

    /**
     * Gets the hash code of the original string, ignoring case like {@link #equals(Object)}.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return this.string.toLowerCase(Locale.ROOT).hashCode();
    }

    /**
     * Checks if {@code obj} is a {@link ConfigurableItemStack} with the same original string, ignoring case.
     *
     * @param obj the object to compare
     * @return {@code true} if the strings match
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }

        if (!(obj instanceof ConfigurableItemStack)) {
            return false;
        }

        return this.string.equalsIgnoreCase(((ConfigurableItemStack) obj).string);
    }

    /**
     * @return the original string in the format {@code ConfigurableItemStack(string)}
     */
    @Override
    public String toString() {
        return "ConfigurableItemStack(" + this.string + ")";
    }

    /**
     * Creates the stack for a string that starts with a directive, such as {@code #sprite}. The Pokémon delegate
     * supplies the built-in preprocessors.
     *
     * @param process gets the full string and its words. Returns the stack and the words that remain for the
     *     processors.
     */
    public record Preprocessor(BiFunction<String, String[], Pair<ItemStack, String[]>> process) {

        private static final Map<String, Preprocessor> PREPROCESSORS = new HashMap<>();

        public static final String SPRITE_DIRECTIVE = "#sprite";
        public static final String POKEBALL_DIRECTIVE = "#pokeball";
        public static final String POKEBALL_LID_DIRECTIVE = "#pokeball_lid";
        public static final String END_DIRECTIVE = "#end";

        private static final Set<String> DIRECTIVES = Set.of(SPRITE_DIRECTIVE, POKEBALL_DIRECTIVE, POKEBALL_LID_DIRECTIVE);

        public static final Preprocessor SPRITE;
        public static final Preprocessor POKEBALL;
        public static final Preprocessor POKEBALL_LID;

        static {
            var preprocessors = Mods.mapDelegate(PokemonDelegate.class, () -> new Preprocessor[0], PokemonDelegate::makeItemPreprocessors);
            SPRITE = preprocessors.length > 0 ? register(SPRITE_DIRECTIVE, preprocessors[0]) : null;
            POKEBALL = preprocessors.length > 1 ? register(POKEBALL_DIRECTIVE, preprocessors[1]) : null;
            POKEBALL_LID = preprocessors.length > 2 ? register(POKEBALL_LID_DIRECTIVE, preprocessors[2]) : null;
        }

        /**
         * Registers the preprocessor for the directive. A preprocessor already registered for it is replaced.
         *
         * @param directive the directive, with the {@code #} prefix, in lower case
         * @param preprocessor the preprocessor
         * @return the preprocessor
         */
        private static Preprocessor register(String directive, Preprocessor preprocessor) {
            PREPROCESSORS.put(directive, preprocessor);
            return preprocessor;
        }

        /**
         * @param directive the first word of the string, with the {@code #} prefix, in lower case
         * @param process gets the full string and its words. Returns the stack and the words that remain for the
         *     processors.
         */
        public static Preprocessor register(String directive, BiFunction<String, String[], Pair<ItemStack, String[]>> process) {
            return register(directive, new Preprocessor(process));
        }

        /**
         * The factory gets the word after the directive. An {@code #end} after that word is optional.
         */
        public static Preprocessor single(Function<String, ItemStack> factory) {
            return new Preprocessor((full, args) -> Pair.of(
                    factory.apply(args[1]),
                    ArrayUtils.coerceTail(args, new String[args.length - (args.length >= 3 && args[2].equalsIgnoreCase(END_DIRECTIVE) ? 3 : 2)])
            ));
        }

        /**
         * The factory gets all words between the directive and {@code #end}. If there is no {@code #end}, it gets all words.
         */
        public static Preprocessor untilEnd(Function<String, ItemStack> factory) {
            return new Preprocessor((full, args) -> {
                var valueBuilder = new StringBuilder();
                var argsBuilder = new StringBuilder();
                var currentBuilder = valueBuilder;
                for (var i = 1; i < args.length; i++) {
                    if (!currentBuilder.isEmpty()) {
                        currentBuilder.append(" ");
                    }

                    var arg = args[i];
                    if (arg.equalsIgnoreCase(END_DIRECTIVE)) {
                        currentBuilder = argsBuilder;
                    } else {
                        currentBuilder.append(arg);
                    }
                }
                return Pair.of(factory.apply(valueBuilder.toString().trim()), argsBuilder.toString().split(" "));
            });
        }

        /**
         * Runs the preprocessor.
         *
         * @param full the full string
         * @param args the words of the string
         * @return the stack and the words that remain for the processors
         */
        private Pair<ItemStack, String[]> execute(String full, String[] args) {
            return this.process.apply(full, args);
        }

        /**
         * Gets the preprocessor for the first word, ignoring case.
         *
         * @param args the words of the string
         * @return the preprocessor, or {@code null} if none is registered for the first word
         */
        private static Preprocessor get(String[] args) {
            return PREPROCESSORS.get(args[0].toLowerCase(Locale.ROOT));
        }

        /**
         * Checks if the word is a built-in directive, ignoring case. {@code #end} is not one.
         *
         * @param arg the word
         * @return {@code true} if the word is a built-in directive
         */
        private static boolean isDirective(String arg) {
            return DIRECTIVES.contains(arg.toLowerCase(Locale.ROOT));
        }

        /**
         * Finds the index of the first word after the directive and its value.
         *
         * @param args the words of the string
         * @return the index after the first {@code #end}. If there is no {@code #end}, the index after the first
         *     word after the directive.
         */
        private static int directiveEnd(String[] args) {
            for (var i = 1; i < args.length; i++) {
                if (args[i].equalsIgnoreCase(END_DIRECTIVE)) {
                    return i + 1;
                }
            }
            return Math.min(2, args.length);
        }
    }

    /**
     * Changes the stack for a word in the format {@code key:value}, such as {@code count:3}. The word is split at the
     * first colon only, so the value can hold colons. The UI processors come from the Pokémon delegate. They are
     * {@code null} if no delegate supplies them.
     *
     * @param process gets the key and the value of the word, and the stack to change
     */
    public record Processor(BiConsumer<String[], ItemStack> process) {

        private static final Map<String, Processor> PROCESSORS = new HashMap<>();

        public static final String COUNT_IDENTIFIER = "count";
        public static final String DAMAGE_IDENTIFIER = "damage";
        public static final String ENCHANTMENT_IDENTIFIER = "enchantment";
        public static final String GLOW_IDENTIFIER = "glow";
        public static final String TOOLTIP_IDENTIFIER = "tooltip";
        public static final String NAME_IDENTIFIER = "name";
        public static final String MODEL_IDENTIFIER = "model";
        public static final String LORE_IDENTIFIER = "lore";

        public static final String UI_IMAGE_IDENTIFIER = "image";
        public static final String UI_HOVER_IMAGE_IDENTIFIER = "hover_image";
        public static final String UI_TEXT_IDENTIFIER = "text";
        public static final String UI_HOVER_TEXT_IDENTIFIER = "hover_text";
        public static final String UI_TEXT_JUSTIFICATION_IDENTIFIER = "text_justification";
        public static final String UI_TEXT_SCALE_IDENTIFIER = "text_scale";
        public static final String UI_X_OFFSET_IDENTIFIER = "x_offset";
        public static final String UI_Y_OFFSET_IDENTIFIER = "y_offset";
        public static final String UI_OFFSET_IDENTIFIER = "offset";
        public static final String UI_X_OVERRIDE_IDENTIFIER = "x_override";
        public static final String UI_Y_OVERRIDE_IDENTIFIER = "y_override";
        public static final String UI_OVERRIDE_IDENTIFIER = "override";
        public static final String UI_Z_LEVEL_IDENTIFIER = "z_level";
        public static final String UI_IMAGE_WIDTH_IDENTIFIER = "image_width";
        public static final String UI_IMAGE_HEIGHT_IDENTIFIER = "image_height";
        public static final String UI_IMAGE_SIZE_IDENTIFIER = "image_size";
        public static final String UI_IMAGE_U_IDENTIFIER = "u";
        public static final String UI_IMAGE_V_IDENTIFIER = "v";
        public static final String UI_IMAGE_UV_IDENTIFIER = "uv";
        public static final String UI_SCALE_X_IDENTIFIER = "scale_x";
        public static final String UI_SCALE_Y_IDENTIFIER = "scale_y";
        public static final String UI_SCALE_IDENTIFIER = "scale";
        public static final String UI_ROTATION_IDENTIFIER = "rotation";
        public static final String UI_RED_IDENTIFIER = "red";
        public static final String UI_GREEN_IDENTIFIER = "green";
        public static final String UI_BLUE_IDENTIFIER = "blue";
        public static final String UI_ALPHA_IDENTIFIER = "alpha";
        public static final String UI_COLOR_IDENTIFIER = "color";
        public static final String UI_HOVER_RED_IDENTIFIER = "hover_red";
        public static final String UI_HOVER_GREEN_IDENTIFIER = "hover_green";
        public static final String UI_HOVER_BLUE_IDENTIFIER = "hover_blue";
        public static final String UI_HOVER_ALPHA_IDENTIFIER = "hover_alpha";
        public static final String UI_HOVER_COLOR_IDENTIFIER = "hover_color";

        public static final Processor COUNT;
        public static final Processor DAMAGE;
        public static final Processor ENCHANTMENT;
        public static final Processor GLOW;
        public static final Processor TOOLTIP;
        public static final Processor NAME;
        public static final Processor MODEL;
        public static final Processor LORE;

        public static final Processor UI_IMAGE;
        public static final Processor UI_HOVER_IMAGE;
        public static final Processor UI_TEXT;
        public static final Processor UI_HOVER_TEXT;
        public static final Processor UI_TEXT_JUSTIFICATION;
        public static final Processor UI_TEXT_SCALE;
        public static final Processor UI_X_OFFSET;
        public static final Processor UI_Y_OFFSET;
        public static final Processor UI_OFFSET;
        public static final Processor UI_X_OVERRIDE;
        public static final Processor UI_Y_OVERRIDE;
        public static final Processor UI_OVERRIDE;
        public static final Processor UI_Z_LEVEL;
        public static final Processor UI_IMAGE_WIDTH;
        public static final Processor UI_IMAGE_HEIGHT;
        public static final Processor UI_IMAGE_SIZE;
        public static final Processor UI_IMAGE_U;
        public static final Processor UI_IMAGE_V;
        public static final Processor UI_IMAGE_UV;
        public static final Processor UI_SCALE_X;
        public static final Processor UI_SCALE_Y;
        public static final Processor UI_SCALE;
        public static final Processor UI_ROTATION;
        public static final Processor UI_RED;
        public static final Processor UI_GREEN;
        public static final Processor UI_BLUE;
        public static final Processor UI_ALPHA;
        public static final Processor UI_COLOR;
        public static final Processor UI_HOVER_RED;
        public static final Processor UI_HOVER_GREEN;
        public static final Processor UI_HOVER_BLUE;
        public static final Processor UI_HOVER_ALPHA;
        public static final Processor UI_HOVER_COLOR;

        static {
            COUNT = register(COUNT_IDENTIFIER, (kv, s) -> s.setCount(Integer.parseInt(kv[1])));
            DAMAGE = register(DAMAGE_IDENTIFIER, (kv, s) -> s.setDamageValue(Integer.parseInt(kv[1])));
            ENCHANTMENT = register(ENCHANTMENT_IDENTIFIER, (kv, s) -> {
                var value = value(kv).toLowerCase(Locale.ROOT);
                var id = value;
                var level = 1;
                var separator = value.lastIndexOf('-');
                if (separator > 0 && TextUtils.isNumber(value.substring(separator + 1))) {
                    id = value.substring(0, separator);
                    level = Integer.parseInt(value.substring(separator + 1));
                }

                var location = ResourceLocation.tryParse(id);
                if (location != null) {
                    var tier = level;
                    Registries.ENCHANTMENT.registryFromRegistryKey().getHolder(location).ifPresent(holder -> ItemUtils.addEnchantment(s, holder, tier));
                }
            });

            GLOW = register(GLOW_IDENTIFIER, (kv, s) -> ItemUtils.applyGlow(s));
            TOOLTIP = register(TOOLTIP_IDENTIFIER, (kv, s) -> ItemUtils.setPixelmonTooltip(s, text(value(kv))));
            NAME = register(NAME_IDENTIFIER, (kv, s) -> ItemUtils.setDisplayName(s, text(value(kv))));
            MODEL = register(MODEL_IDENTIFIER, (kv, s) -> ItemUtils.setCustomModelData(s, Integer.parseInt(value(kv))));
            LORE = register(LORE_IDENTIFIER, (kv, s) -> ItemUtils.addDisplayLore(s, text(value(kv))));

            var processors = Mods.isDelegatePresent(PokemonDelegate.class) ? Mods.pokemon().makeItemProcessors() : new Processor[0];
            if (processors.length > 0) {
                UI_IMAGE = register(UI_IMAGE_IDENTIFIER, processors[0]);
                UI_HOVER_IMAGE = register(UI_HOVER_IMAGE_IDENTIFIER, processors[1]);
                UI_TEXT = register(UI_TEXT_IDENTIFIER, processors[2]);
                UI_HOVER_TEXT = register(UI_HOVER_TEXT_IDENTIFIER, processors[3]);
                UI_TEXT_JUSTIFICATION = register(UI_TEXT_JUSTIFICATION_IDENTIFIER, processors[4]);
                UI_TEXT_SCALE = register(UI_TEXT_SCALE_IDENTIFIER, processors[5]);
                UI_X_OFFSET = register(UI_X_OFFSET_IDENTIFIER, processors[6]);
                UI_Y_OFFSET = register(UI_Y_OFFSET_IDENTIFIER, processors[7]);
                UI_OFFSET = register(UI_OFFSET_IDENTIFIER, processors[8]);
                UI_X_OVERRIDE = register(UI_X_OVERRIDE_IDENTIFIER, processors[9]);
                UI_Y_OVERRIDE = register(UI_Y_OVERRIDE_IDENTIFIER, processors[10]);
                UI_OVERRIDE = register(UI_OVERRIDE_IDENTIFIER, processors[11]);
                UI_Z_LEVEL = register(UI_Z_LEVEL_IDENTIFIER, processors[12]);
                UI_IMAGE_WIDTH = register(UI_IMAGE_WIDTH_IDENTIFIER, processors[13]);
                UI_IMAGE_HEIGHT = register(UI_IMAGE_HEIGHT_IDENTIFIER, processors[14]);
                UI_IMAGE_SIZE = register(UI_IMAGE_SIZE_IDENTIFIER, processors[15]);
                UI_IMAGE_U = register(UI_IMAGE_U_IDENTIFIER, processors[16]);
                UI_IMAGE_V = register(UI_IMAGE_V_IDENTIFIER, processors[17]);
                UI_IMAGE_UV = register(UI_IMAGE_UV_IDENTIFIER, processors[18]);
                UI_SCALE_X = register(UI_SCALE_X_IDENTIFIER, processors[19]);
                UI_SCALE_Y = register(UI_SCALE_Y_IDENTIFIER, processors[20]);
                UI_SCALE = register(UI_SCALE_IDENTIFIER, processors[21]);
                UI_ROTATION = register(UI_ROTATION_IDENTIFIER, processors[22]);
                UI_RED = register(UI_RED_IDENTIFIER, processors[23]);
                UI_GREEN = register(UI_GREEN_IDENTIFIER, processors[24]);
                UI_BLUE = register(UI_BLUE_IDENTIFIER, processors[25]);
                UI_ALPHA = register(UI_ALPHA_IDENTIFIER, processors[26]);
                UI_COLOR = register(UI_COLOR_IDENTIFIER, processors[27]);
                UI_HOVER_RED = register(UI_HOVER_RED_IDENTIFIER, processors[28]);
                UI_HOVER_GREEN = register(UI_HOVER_GREEN_IDENTIFIER, processors[29]);
                UI_HOVER_BLUE = register(UI_HOVER_BLUE_IDENTIFIER, processors[30]);
                UI_HOVER_ALPHA = register(UI_HOVER_ALPHA_IDENTIFIER, processors[31]);
                UI_HOVER_COLOR = register(UI_HOVER_COLOR_IDENTIFIER, processors[32]);
            } else {
                UI_IMAGE = null;
                UI_HOVER_IMAGE = null;
                UI_TEXT = null;
                UI_HOVER_TEXT = null;
                UI_TEXT_JUSTIFICATION = null;
                UI_TEXT_SCALE = null;
                UI_X_OFFSET = null;
                UI_Y_OFFSET = null;
                UI_OFFSET = null;
                UI_X_OVERRIDE = null;
                UI_Y_OVERRIDE = null;
                UI_OVERRIDE = null;
                UI_Z_LEVEL = null;
                UI_IMAGE_WIDTH = null;
                UI_IMAGE_HEIGHT = null;
                UI_IMAGE_SIZE = null;
                UI_IMAGE_U = null;
                UI_IMAGE_V = null;
                UI_IMAGE_UV = null;
                UI_SCALE_X = null;
                UI_SCALE_Y = null;
                UI_SCALE = null;
                UI_ROTATION = null;
                UI_RED = null;
                UI_GREEN = null;
                UI_BLUE = null;
                UI_ALPHA = null;
                UI_COLOR = null;
                UI_HOVER_RED = null;
                UI_HOVER_GREEN = null;
                UI_HOVER_BLUE = null;
                UI_HOVER_ALPHA = null;
                UI_HOVER_COLOR = null;
            }
        }

        /**
         * Registers the processor for the identifier. A processor already registered for it is replaced.
         *
         * @param identifier the key before the first colon, in lower case
         * @param processor the processor
         * @return the processor
         */
        private static Processor register(String identifier, Processor processor) {
            PROCESSORS.put(identifier, processor);
            return processor;
        }

        /**
         * @param identifier the key before the first colon, in lower case
         * @param process gets the key and the value of the word, and the stack to change. The value is at index 1,
         *     with all its colons. It is empty if the word has no colon. Use {@link #value(String[])} to read it.
         */
        public static Processor register(String identifier, BiConsumer<String[], ItemStack> process) {
            return register(identifier, new Processor(process));
        }

        /**
         * Runs the processor on the stack.
         *
         * @param kv the word split at each colon
         * @param stack the stack to change
         */
        private void execute(String[] kv, ItemStack stack) {
            this.process.accept(kv, stack);
        }

        /**
         * Runs the processor for the key on the stack. If no processor is registered for the key, nothing happens.
         *
         * @param kv the key and the value of the word
         * @param stack the stack to change
         */
        private static void getAndExecute(String[] kv, ItemStack stack) {
            var processor = Processor.get(kv);
            if (processor != null) {
                processor.execute(kv, stack);
            }
        }

        /**
         * Splits a word at its first colon.
         *
         * @param word the word
         * @return the key and the value. The value is empty if the word has no colon.
         */
        private static String[] split(String word) {
            var colon = word.indexOf(':');
            return colon < 0 ? new String[]{word, ""} : new String[]{word.substring(0, colon), word.substring(colon + 1)};
        }

        /**
         * Gets the value of a word. Processors that read only index 1 of the array see the same value.
         *
         * @param kv the key and the value of the word
         * @return the value, with all its colons, or an empty string if there is none
         */
        public static String value(String[] kv) {
            return kv.length < 2 ? "" : String.join(":", Arrays.copyOfRange(kv, 1, kv.length));
        }

        /**
         * Turns a value into text: {@code _} becomes a space, and {@code \_} becomes {@code _}.
         *
         * @param value the value of a word
         * @return the text
         */
        public static String text(String value) {
            var text = new StringBuilder(value.length());
            for (var i = 0; i < value.length(); i++) {
                var c = value.charAt(i);
                if (c == '\\' && i + 1 < value.length() && value.charAt(i + 1) == '_') {
                    text.append('_');
                    i++;
                } else {
                    text.append(c == '_' ? ' ' : c);
                }
            }
            return text.toString();
        }

        /**
         * Gets the processor for the key, ignoring case.
         *
         * @param kv the word split at each colon
         * @return the processor, or {@code null} if none is registered for the key
         */
        private static Processor get(String[] kv) {
            return PROCESSORS.get(kv[0].toLowerCase(Locale.ROOT));
        }
    }

    /**
     * Serializes a {@link ConfigurableItemStack} to and from its original string in JSON.
     */
    public static class TypeAdapter implements JsonSerializer<ConfigurableItemStack>, JsonDeserializer<ConfigurableItemStack> {

        /**
         * Creates a stack from the JSON string.
         *
         * @param json the JSON string
         * @param typeOfT the type to deserialize to
         * @param context the deserialization context
         * @return the new stack
         * @throws JsonParseException if the JSON element is not a string
         */
        @Override
        public ConfigurableItemStack deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return ConfigurableItemStack.of(json.getAsString());
        }

        /**
         * Writes the original string of the stack as a JSON string.
         *
         * @param src the stack
         * @param typeOfSrc the type of the stack
         * @param context the serialization context
         * @return the JSON string
         */
        @Override
        public JsonElement serialize(ConfigurableItemStack src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.originalString());
        }
    }
}
