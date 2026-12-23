package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.locale.Language;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.NbtContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.ScoreContents;
import net.minecraft.network.chat.contents.SelectorContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterial;
import net.minecraft.world.item.armortrim.TrimPattern;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WrittenBookContent;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Makes the texts and the item stacks of one serverbound decode safe for server code, which does not trust the client.
 * <p>
 * The text rule: a text loses its click events, hover events and insertions, also in its siblings and in the
 * component arguments of its translatable contents, and keeps its other style. Contents other than literal,
 * translatable and keybind contents become literal text: the text that a client shows for them without resolving them,
 * which is the pattern of a selector and nothing for a score or NBT path. Their separators go. Thus, server code
 * cannot resolve a text into events or NBT.
 * <p>
 * The size of a text is the work that server code does when it visits the text, for example with
 * {@link Component#getString()}. Each visit of a component counts one, also when its contents give nothing. Each part
 * that the contents give counts one, plus one for each of its characters. A translatable text gives the parts of its
 * format, as {@link TranslatableContents} splits it in the current {@link Language}, and visits each component
 * argument once for each time that the format uses it. Thus, each use of an argument counts at least one, and nested
 * translatable texts that use their argument twice double the size at each level. A format that vanilla refuses
 * counts each argument once for each {@code %} in it. On a loader that keeps a translation as a text, such as
 * NeoForge for a lang file entry that is an array, the translatable text shows that text and not the format, so the
 * size counts that text and the arguments that it inserts ({@link Translations}). All texts of the decode, also those
 * in item stacks, share one budget of sizes. A text that is larger than the budget left makes the decode fail.
 * <p>
 * A text that nests translatable texts deeper than {@link #MAX_TRANSLATION_DEPTH} levels makes the decode fail too. A
 * text that nests siblings and arguments deeper than {@link #MAX_TEXT_DEPTH} levels does so too, and one that nests
 * deeper than the stack of the decoding thread allows makes the decode fail with a
 * {@link DecoderException}, and not with a {@link StackOverflowError}.
 * <p>
 * The text rule applies to each text that vanilla data components of an item stack hold: the custom name, the item
 * name, the lore, the pages of a written book, and the descriptions of an inline trim material or trim pattern. It
 * applies to the stacks inside a container, a bundle, charged projectiles and the food conversion too. Only the
 * components that the client sent change. The components of the item prototype stay.
 * <p>
 * Vanilla's codecs read the texts and the stacks with {@link UntrustedOps}, and this class tells its own steps too, so
 * that a value that takes too long ends the decode ({@link DecodeWork}). A decode reads at most {@link #MAX_STACKS}
 * stacks.
 */
@NullMarked
final class UntrustedContent {

    /**
     * The data component types whose values hold texts or item stacks, which get the text rule.
     */
    static final Set<DataComponentType<?>> TEXT_TYPES = Set.of(DataComponents.CUSTOM_NAME, DataComponents.ITEM_NAME,
        DataComponents.LORE, DataComponents.WRITTEN_BOOK_CONTENT, DataComponents.TRIM, DataComponents.CONTAINER,
        DataComponents.BUNDLE_CONTENTS, DataComponents.CHARGED_PROJECTILES, DataComponents.FOOD);

    /**
     * The most translatable texts that a serverbound text can nest, one in an argument of the other, counted with the
     * translatable texts of the translations that they show. A visit on NeoForge looks at each translatable text that
     * encloses the visited one, so its work grows with this depth. Texts that people write nest a few levels, for
     * example a chat message with a player name and an item name.
     */
    static final int MAX_TRANSLATION_DEPTH = 16;

    /**
     * The most levels of siblings and arguments that a serverbound text can nest. Texts that people write nest a few
     * levels, and code that puts each line into the one before it nests some tens. The limit keeps the JSON of a text
     * below 255 levels, which later versions of Gson refuse.
     */
    static final int MAX_TEXT_DEPTH = 100;

    /**
     * The most values of the type {@link ItemStack} that one message of a client can hold, also in lists, maps and
     * nested records. An empty stack counts, so that the number depends only on the lists of the message, and not on how
     * full a chest is. A stack inside a stack, such as in a shulker box or a bundle, does not count: a box of 27 full
     * bundles can hold more than 1700 stacks, and an addon cannot send one box in two messages. The time of the decode
     * limits those.
     */
    static final int MAX_STACKS = 256;

    private static final Pattern FORMAT = Pattern.compile("%(?:(\\d+)\\$)?([A-Za-z%]|$)");

    private static final long CAP = Long.MAX_VALUE / 4;

    private static final Object[] NO_ARGUMENTS = new Object[0];

    private static final StreamCodec<ByteBuf, Tag> TAGS = ByteBufCodecs.tagCodec(() -> NbtAccounter.create(2_097_152L));

    private static final StreamCodec<RegistryFriendlyByteBuf, ItemStack> VALIDATED_STACKS = ItemStack.validatedStreamCodec(ItemStack.OPTIONAL_STREAM_CODEC);

    private static final String SELECTOR = "selector";

    private static final List<String> REMOVED_KEYS = List.of("clickEvent", "hoverEvent", "insertion", "separator");

    private final Translations translations;

    private final DecodeWork work;

    private long budget;

    private int stacks;

    /**
     * Creates the state of one decode with the translation hooks of the active loader.
     *
     * @param budget the largest total size that the texts of the decode can have
     * @param work the time of the decode
     */
    UntrustedContent(long budget, DecodeWork work) {
        this(budget, work, Translations.ofLoader());
    }

    /**
     * Creates the state of one decode.
     *
     * @param budget the largest total size that the texts of the decode can have
     * @param work the time of the decode
     * @param translations the translation hooks of the loader
     */
    UntrustedContent(long budget, DecodeWork work, Translations translations) {
        this.budget = budget;
        this.work = work;
        this.translations = translations;
    }

    /**
     * Reads a text as {@link ComponentSerialization#STREAM_CODEC} does, and applies the text rule. Before the decode,
     * the click events, hover events, insertions and separators are removed from the tag, so that the decode does not
     * read the item stacks and entity data of a hover event and the separators, and the pattern of each selector is
     * replaced, so that the decode does not parse and log a pattern of the client.
     *
     * @param buffer the buffer to read from
     * @return the safe text
     * @throws DecoderException if the bytes do not hold a valid text, the decode takes too long, the text is larger than
     *     the budget left, nests translatable texts deeper than {@link #MAX_TRANSLATION_DEPTH} levels, nests siblings and
     *     arguments deeper than {@link #MAX_TEXT_DEPTH} levels, or nests deeper than the stack allows. Then the debug log shows the top frames of the {@link StackOverflowError}.
     */
    Component readText(RegistryFriendlyByteBuf buffer) {
        try {
            var tag = TAGS.decode(buffer);
            var patterns = new ArrayList<String>();
            prepare(tag, patterns);

            var ops = UntrustedOps.tags(buffer.registryAccess(), this.work);
            var component = ComponentSerialization.CODEC.parse(ops, tag).result()
                .orElseThrow(() -> new DecoderException("A text is not valid."));
            return this.spend(sanitize(component, patterns, 0));
        } catch (StackOverflowError e) {
            RecordCodec.logOverflow("a text", e);
            throw new DecoderException("A text nests deeper than the stack of the decode allows.");
        }
    }

    /**
     * Reads a stack as {@link ItemStack#OPTIONAL_STREAM_CODEC} does, and checks that it encodes with
     * {@link ItemStack#CODEC}, as {@link ItemStack#validatedStreamCodec} does. The texts of the stack are not safe before
     * {@link #stack(ItemStack)}.
     *
     * @param buffer the buffer to read from
     * @return the stack
     * @throws OverworkException if the decode already read {@link #MAX_STACKS} stacks, or takes too long
     * @throws DecoderException if the bytes do not hold a valid stack
     */
    ItemStack readStack(RegistryFriendlyByteBuf buffer) {
        if (++this.stacks > MAX_STACKS) {
            throw new OverworkException("The message has more than " + MAX_STACKS + " item stacks. Send them in more than one message.",
                "No setting changes this limit. The addon must send at most " + MAX_STACKS + " stacks in one message.");
        }
        return VALIDATED_STACKS.decode(UntrustedOps.limit(buffer, this.work));
    }

    /**
     * Applies the text rule to the texts that the client sent in a stack and in the stacks it holds.
     *
     * @param stack the stack, which this method changes
     * @return the stack
     * @throws DecoderException if a text is larger than the budget left, or the stack holds stacks deeper than
     *     {@link RecordCodec#MAX_DEPTH} levels
     */
    ItemStack stack(ItemStack stack) {
        return this.stack(stack, 0);
    }

    /**
     * Copies a component with the text rule.
     *
     * @param component the component to copy
     * @param patterns the selector patterns of the client, by the index that {@link #prepare(Tag, List)}
     *     put in their place, or an empty list if the patterns were not replaced
     * @param depth the nesting depth of the component
     * @return a new component
     * @throws DecoderException if the depth is more than {@link #MAX_TEXT_DEPTH}
     */
    static MutableComponent sanitize(Component component, List<String> patterns, int depth) {
        if (depth > MAX_TEXT_DEPTH) {
            throw new DecoderException("A text nests deeper than " + MAX_TEXT_DEPTH + " levels.");
        }

        var contents = component.getContents();
        if (contents instanceof SelectorContents selector) {
            contents = PlainTextContents.create(patternOf(selector, patterns));
        } else if (!(contents instanceof PlainTextContents || contents instanceof TranslatableContents || contents instanceof KeybindContents)) {
            var text = new StringBuilder();
            contents.visit(part -> {
                text.append(part);
                return Optional.empty();
            });
            contents = PlainTextContents.create(text.toString());
        }

        if (contents instanceof TranslatableContents translatable) {
            var arguments = translatable.getArgs().clone();
            for (var i = 0; i < arguments.length; i++) {
                if (arguments[i] instanceof Component argument) {
                    arguments[i] = sanitize(argument, patterns, depth + 1);
                }
            }

            contents = new TranslatableContents(translatable.getKey(), translatable.getFallback(), arguments);
        }

        var style = component.getStyle().withClickEvent(null).withHoverEvent(null).withInsertion(null);
        var copy = MutableComponent.create(contents).setStyle(style);
        for (var sibling : component.getSiblings()) {
            copy.append(sanitize(sibling, patterns, depth + 1));
        }

        return copy;
    }

    /**
     * Gives the size of a text, which is one for the visit of the text, plus the parts that its contents give and
     * their characters, plus the size of each sibling. It looks at each part of the text and of the translations that
     * it shows once, so it takes time in proportion to them, not to the size.
     *
     * @param component the text, which has only literal, translatable and keybind contents
     * @return the size, or {@code Long.MAX_VALUE / 4} if it is larger
     * @throws DecoderException if the text nests translatable texts deeper than {@link #MAX_TRANSLATION_DEPTH}
     *     levels
     */
    long size(Component component) {
        return this.size(component, new ArrayDeque<>());
    }

    /**
     * @param depth the nesting depth of a stack
     * @throws DecoderException if the depth is more than {@link RecordCodec#MAX_DEPTH}
     */
    private static void requireDepth(int depth) {
        if (depth >= RecordCodec.MAX_DEPTH) {
            throw new DecoderException("The item stack holds stacks deeper than " + RecordCodec.MAX_DEPTH + " levels.");
        }
    }

    /**
     * Applies the text rule to a stack and the stacks it holds.
     *
     * @param stack the stack, which this method changes
     * @param depth the nesting depth of the stack
     * @return the stack
     */
    private ItemStack stack(ItemStack stack, int depth) {
        if (stack.isEmpty()) {
            return stack;
        }

        requireDepth(depth);
        this.work.step(1L);
        var next = depth + 1;
        var patch = stack.getComponentsPatch();
        var profile = patch.get(DataComponents.PROFILE);
        if (profile != null && profile.isPresent() && !profile.get().isResolved()) {
            this.work.charge(DecodeWork.PROFILE_NANOS);
        }

        this.replace(stack, patch, DataComponents.CUSTOM_NAME, this::text);
        this.replace(stack, patch, DataComponents.ITEM_NAME, this::text);
        this.replace(stack, patch, DataComponents.LORE, lore -> new ItemLore(lore.lines().stream().map(this::text).toList()));
        this.replace(stack, patch, DataComponents.WRITTEN_BOOK_CONTENT, this::book);
        this.replace(stack, patch, DataComponents.TRIM, this::trim);
        this.replace(stack, patch, DataComponents.CONTAINER, container -> ItemContainerContents.fromItems(this.stacks(container.stream(), next)));
        this.replace(stack, patch, DataComponents.BUNDLE_CONTENTS, bundle -> new BundleContents(this.stacks(bundle.itemCopyStream(), next)));
        this.replace(stack, patch, DataComponents.CHARGED_PROJECTILES, projectiles -> ChargedProjectiles.of(this.stacks(projectiles.getItems().stream(), next)));
        this.replace(stack, patch, DataComponents.FOOD, food -> this.food(food, next));
        return stack;
    }

    /**
     * Replaces the value of a component type that the client sent.
     *
     * @param stack the stack to change
     * @param patch the components that the client sent
     * @param type the component type
     * @param sanitizer gives the safe value
     * @param <T> the type of the value
     */
    private <T> void replace(ItemStack stack, DataComponentPatch patch, DataComponentType<T> type, UnaryOperator<T> sanitizer) {
        var value = patch.get(type);
        if (value != null && value.isPresent()) {
            stack.set(type, sanitizer.apply(value.get()));
        }
    }

    /**
     * Applies the text rule to stacks.
     *
     * @param stacks copies of the stacks
     * @param depth the nesting depth of the stacks
     * @return the safe stacks
     */
    private List<ItemStack> stacks(Stream<ItemStack> stacks, int depth) {
        return stacks.map(stack -> this.stack(stack, depth)).toList();
    }

    /**
     * Applies the text rule to the pages of a book. The book stays unresolved if it is: resolving a safe page does
     * not change it.
     *
     * @param book the book
     * @return the safe book
     */
    private WrittenBookContent book(WrittenBookContent book) {
        var pages = book.pages().stream().map(page -> page.map(this::text)).toList();
        return new WrittenBookContent(book.title(), book.author(), book.generation(), pages, book.resolved());
    }

    /**
     * Applies the text rule to the descriptions of an inline trim material and an inline trim pattern.
     *
     * @param trim the trim
     * @return the safe trim
     */
    private ArmorTrim trim(ArmorTrim trim) {
        var material = trim.material();
        var pattern = trim.pattern();
        if (material.kind() != Holder.Kind.DIRECT && pattern.kind() != Holder.Kind.DIRECT) {
            return trim;
        }

        if (material.kind() == Holder.Kind.DIRECT) {
            var value = material.value();
            material = Holder.direct(new TrimMaterial(value.assetName(), value.ingredient(), value.itemModelIndex(),
                value.overrideArmorMaterials(), this.text(value.description())));
        }

        if (pattern.kind() == Holder.Kind.DIRECT) {
            var value = pattern.value();
            pattern = Holder.direct(new TrimPattern(value.assetId(), value.templateItem(), this.text(value.description()), value.decal()));
        }

        return new ArmorTrim(material, pattern, trim.equals(trim.withTooltip(true)));
    }

    /**
     * Applies the text rule to the stack that food turns into.
     *
     * @param food the food
     * @param depth the nesting depth of the stack
     * @return the safe food
     */
    private FoodProperties food(FoodProperties food, int depth) {
        if (food.usingConvertsTo().isEmpty()) {
            return food;
        }

        var converted = this.stack(food.usingConvertsTo().get().copy(), depth);
        return new FoodProperties(food.nutrition(), food.saturation(), food.canAlwaysEat(), food.eatSeconds(), Optional.of(converted),
            food.effects());
    }

    /**
     * Copies a text of an item stack with the text rule.
     *
     * @param component the text
     * @return the safe text
     */
    private Component text(Component component) {
        return this.spend(sanitize(component, List.of(), 0));
    }

    /**
     * Takes the size of a safe text from the budget.
     *
     * @param component the safe text
     * @return the text
     * @throws DecoderException if the text is larger than the budget left
     */
    private MutableComponent spend(MutableComponent component) {
        var size = this.size(component);
        if (size > this.budget) {
            throw new DecoderException("The texts of the value expand to more than the budget of the decode allows. "
                + "A text has the size " + (size >= CAP ? "more than " + CAP : size) + ", and " + this.budget + " is left.");
        }

        this.budget -= size;
        return component;
    }

    /**
     * Prepares the tag of a text for the decode. It removes the click events, hover events, insertions and
     * separators, which the text rule removes anyway. Vanilla reads a separator of NBT contents twice, so nested
     * separators would take exponential time. Then each compound that is left is a text component or a part of one,
     * and the pattern of each selector in it is replaced with its index in the list, which is a valid selector that
     * the decode parses without a log line.
     *
     * @param tag the tag to change
     * @param patterns the list to add the patterns to
     */
    private static void prepare(Tag tag, List<String> patterns) {
        if (tag instanceof CompoundTag compound) {
            for (var key : REMOVED_KEYS) {
                compound.remove(key);
            }

            if (compound.get(SELECTOR) instanceof StringTag selector) {
                compound.putString(SELECTOR, Integer.toString(patterns.size()));
                patterns.add(selector.getAsString());
            }

            for (var key : compound.getAllKeys()) {
                prepare(compound.get(key), patterns);
            }

            return;
        }

        if (tag instanceof ListTag list) {
            for (var element : list) {
                prepare(element, patterns);
            }
        }
    }

    /**
     * @param selector a selector of a decoded text
     * @param patterns the patterns of the client, or an empty list if the patterns were not replaced
     * @return the pattern of the client
     */
    private static String patternOf(SelectorContents selector, List<String> patterns) {
        var pattern = selector.getPattern();
        if (patterns.isEmpty()) {
            return pattern;
        }

        try {
            return patterns.get(Integer.parseInt(pattern));
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            return pattern;
        }
    }

    /**
     * Gives the size of a text while the translatable texts of the stack are visited.
     *
     * @param component the text
     * @param stack the translatable texts that enclose the text, the innermost first
     * @return the size
     */
    private long size(Component component, Deque<Frame> stack) {
        this.work.step(1L);
        var size = add(1L, this.sizeOf(component.getContents(), stack));
        for (var sibling : component.getSiblings()) {
            size = add(size, this.size(sibling, stack));
        }

        return size;
    }

    /**
     * Gives the size of the parts that contents give. Contents that insert an argument give the argument of the
     * innermost translatable text. Contents of a translation text whose parts cannot be counted, because they are of
     * a type that neither vanilla nor the hooks know, give the largest size, so the text is refused. Keybind contents
     * visit a text of their name, literal or translatable, which counts one more visit. An empty name counts no more,
     * because the size of its literal text already counts a part that the text does not give.
     *
     * @param contents the contents
     * @param stack the translatable texts that enclose the contents, the innermost first
     * @return the size
     */
    private long sizeOf(ComponentContents contents, Deque<Frame> stack) {
        if (contents instanceof PlainTextContents plain) {
            return 1L + plain.text().length();
        }

        if (contents instanceof TranslatableContents translatable) {
            return this.translationSize(translatable, stack);
        }

        if (contents instanceof KeybindContents keybind) {
            var name = keybind.getName();
            var nested = Math.max(1L + name.length(), this.translationSize(new TranslatableContents(name, null, NO_ARGUMENTS), stack));
            return name.isEmpty() ? nested : add(1L, nested);
        }

        var index = this.translations.insertedArgument().applyAsInt(contents);
        if (index >= 0) {
            return insertedSize(index, stack);
        }

        if (contents instanceof SelectorContents || contents instanceof ScoreContents || contents instanceof NbtContents) {
            return visitedSize(contents);
        }

        return CAP;
    }

    /**
     * Gives the size of the parts of translatable contents. The parts are the translation as a text if the hooks
     * give one, and else the parts of the format. As on NeoForge, translatable contents that a translatable text of
     * the stack already visits give nothing.
     *
     * @param translatable the translatable contents
     * @param stack the translatable texts that enclose the contents, the innermost first
     * @return the size
     * @throws DecoderException if the stack already holds {@link #MAX_TRANSLATION_DEPTH} translatable texts
     */
    private long translationSize(TranslatableContents translatable, Deque<Frame> stack) {
        for (var frame : stack) {
            if (frame.contents() == translatable) {
                return 0L;
            }
        }

        if (stack.size() >= MAX_TRANSLATION_DEPTH) {
            throw new DecoderException("A text nests translatable texts deeper than " + MAX_TRANSLATION_DEPTH + " levels.");
        }

        var arguments = translatable.getArgs();
        var sizes = new long[arguments.length];
        stack.push(new Frame(translatable, null));
        try {
            for (var i = 0; i < arguments.length; i++) {
                sizes[i] = arguments[i] instanceof Component argument ? this.size(argument, stack) : 1L + String.valueOf(arguments[i]).length();
            }
        } finally {
            stack.pop();
        }

        stack.push(new Frame(translatable, sizes));
        try {
            var component = this.translations.components().apply(translatable.getKey());
            if (component != null) {
                return this.size(component, stack);
            }

            var language = Language.getInstance();
            var fallback = translatable.getFallback();
            var format = fallback == null ? language.getOrDefault(translatable.getKey()) : language.getOrDefault(translatable.getKey(), fallback);
            this.work.stepText(format.length());
            return formatSize(format, sizes);
        } finally {
            stack.pop();
        }
    }

    /**
     * Gives the size of contents that insert an argument of the innermost translatable text, as NeoForge's
     * {@code neoforge:inserting} contents do. With no such argument, they give the text {@code %N$s}. An argument
     * that inserts an argument of its own translatable text gives the largest size, so the text is refused.
     *
     * @param index the index of the argument
     * @param stack the translatable texts that enclose the contents, the innermost first
     * @return the size
     */
    private static long insertedSize(int index, Deque<Frame> stack) {
        var top = stack.peek();
        if (top == null || index >= top.contents().getArgs().length) {
            return 1L + ("%" + (index + 1) + "$s").length();
        }

        var arguments = top.arguments();
        return arguments == null ? CAP : arguments[index];
    }

    /**
     * Gives the size of the parts that vanilla contents give without being resolved. These contents do not show
     * arguments.
     *
     * @param contents selector, score or NBT contents
     * @return the size
     */
    private static long visitedSize(ComponentContents contents) {
        var size = new long[1];
        contents.visit(part -> {
            size[0] = add(size[0], 1L + part.length());
            return Optional.empty();
        });
        return size[0];
    }

    /**
     * Gives the size of a translatable format with the rules of {@code TranslatableContents.decomposeTemplate}. A
     * format that it refuses is one literal part, and each argument counts once for each {@code %} in the format.
     * Vanilla shows no argument for such a format. But a loader that keeps a translation as a text, and whose hooks
     * this decode does not have, can show the arguments, and its string form has a {@code %} for each argument that
     * the text shows. Thus, the count is not lower than the work of such a text.
     *
     * @param format the format
     * @param arguments the size of each argument
     * @return the size of the parts that the format gives
     */
    private static long formatSize(String format, long[] arguments) {
        var refused = refusedSize(format, arguments);
        var matcher = FORMAT.matcher(format);
        var size = 0L;
        var next = 0;
        var end = 0;
        while (matcher.find(end)) {
            var start = matcher.start();
            if (start > end) {
                if (format.indexOf('%', end, start) >= 0) {
                    return refused;
                }

                size += 1L + start - end;
            }

            var conversion = matcher.group(2);
            var position = matcher.group(1);
            if ("%".equals(conversion) && position == null) {
                size += 2;
            } else {
                if (!"s".equals(conversion)) {
                    return refused;
                }

                var index = position == null ? next++ : parsePosition(position);
                if (index < 0 || index >= arguments.length) {
                    return refused;
                }

                size = add(size, arguments[index]);
            }

            end = matcher.end();
        }

        if (end < format.length()) {
            if (format.indexOf('%', end) >= 0) {
                return refused;
            }

            size += 1L + format.length() - end;
        }

        return Math.min(size, CAP);
    }

    /**
     * @param format a format that {@code TranslatableContents.decomposeTemplate} refuses
     * @param arguments the size of each argument
     * @return the size of the format as one literal part, plus the size of each argument once for each {@code %} in
     *     the format
     */
    private static long refusedSize(String format, long[] arguments) {
        var uses = format.chars().filter(character -> character == '%').count();
        var size = 1L + format.length();
        for (var argument : arguments) {
            size = add(size, uses > 0 && argument > CAP / uses ? CAP : argument * uses);
        }

        return size;
    }

    /**
     * @param position the digits of an argument position, which start at {@code 1}
     * @return the index of the argument, or {@code -1} if the number is too large
     */
    private static int parsePosition(String position) {
        try {
            return Integer.parseInt(position) - 1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * @param first a size, at most {@code Long.MAX_VALUE / 4} plus the length of a string
     * @param second a size, at most {@code Long.MAX_VALUE / 4}
     * @return the sum, at most {@code Long.MAX_VALUE / 4}
     */
    private static long add(long first, long second) {
        return Math.min(first + second, CAP);
    }

    /**
     * A translatable text that a visit is in.
     *
     * @param contents the contents of the translatable text
     * @param arguments the size of each argument, or {@code null} while the sizes of the arguments are counted
     */
    private record Frame(TranslatableContents contents, long @Nullable [] arguments) {}

    /**
     * The translation hooks of a loader that keeps some translations as texts, as NeoForge does.
     *
     * @param components gives the translation of a key in the current language as a text, or {@code null} if the
     *     translation is a string or there is none
     * @param insertedArgument gives the index of the argument that contents of a translation text insert, or
     *     {@code -1} if the contents insert no argument
     */
    record Translations(Function<String, @Nullable Component> components, ToIntFunction<ComponentContents> insertedArgument) {

        /**
         * The hooks of a loader that keeps every translation as a string.
         */
        static final Translations NONE = new Translations(key -> null, contents -> -1);

        /**
         * Gives the hooks of the active loader, or {@link #NONE} if no loader is active.
         *
         * @return the hooks
         */
        static Translations ofLoader() {
            if (!Mods.isDelegatePresent(ModLoaderDelegate.class)) {
                return NONE;
            }

            ModLoaderDelegate loader = Mods.modLoader();
            return new Translations(loader::componentTranslation, loader::insertedArgument);
        }
    }
}
