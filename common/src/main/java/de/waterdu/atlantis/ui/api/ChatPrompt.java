package de.waterdu.atlantis.ui.api;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.server.CommandUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Asks a player to type a line in chat, for example a new value for an editor page. The line that answers the prompt
 * is not broadcast. A player has at most one prompt: a new prompt, a page that opens for the player, a logout and the
 * teardown of the addon that asked end the old prompt. A prompt that {@link Builder#endsOnReload() ends on a reload}
 * also ends when a config of the addon that asked is read again. The callbacks run on the server thread.
 *
 * <pre>{@code
 * static final ChatPrompt NAME = ChatPrompt.builder()
 *         .message(Tags.GRAY + "Type the new name, or " + Tags.WHITE + "cancel" + Tags.GRAY + ":")
 *         .validator(text -> text.length() > 32 ? Tags.RED + "The name is too long!" : null)
 *         .build();
 *
 * var reference = PlayerReference.get(player);
 * AtlantisUI.close(player);
 * NAME.ask(player, name -> {
 *     gym.setName(name);
 *     AtlantisUI.open(reference, new GymEditor(gym));
 * }, reason -> {
 *     if (reason == ChatPrompt.EndReason.CANCELLED || reason == ChatPrompt.EndReason.TIMED_OUT) {
 *         AtlantisUI.open(reference, new GymEditor(gym));
 *     }
 * });
 * }</pre>
 *
 * Use a {@link PlayerReference} in the callbacks, not the {@link ServerPlayer}: the player can respawn before the
 * answer, and then has a new entity.
 * <p>
 * A chat message holds at most 256 characters. For longer text, the player types
 * {@code /atlantis prompt append <text>} for each part, and then the last part in chat or with
 * {@code /atlantis prompt answer <text>}. The parts are joined with a space. {@code /atlantis prompt cancel} ends the
 * prompt.
 */
public final class ChatPrompt {

    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();
    private static final Set<AddonContext> HOOKED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final String TEXT = "text";

    private final @Nullable Object message;
    private final Function<String, @Nullable Object> validator;
    private final String cancelWord;
    private final @Nullable Duration timeout;
    private final Supplier<@Nullable Object> cancelledMessage;
    private final Supplier<@Nullable Object> timedOutMessage;
    private final @Nullable Object emptyMessage;
    private final boolean keepWhiteSpace;
    private final boolean endsOnReload;
    private final Supplier<@Nullable Object> reloadedMessage;

    /**
     * Creates a prompt. Use {@link #builder()}.
     *
     * @param builder the builder
     */
    private ChatPrompt(Builder builder) {
        this.message = builder.message;
        this.validator = builder.validator;
        this.cancelWord = builder.cancelWord;
        this.timeout = builder.timeout;
        this.cancelledMessage = builder.cancelledMessage;
        this.timedOutMessage = builder.timedOutMessage;
        this.emptyMessage = builder.emptyMessage;
        this.keepWhiteSpace = builder.keepWhiteSpace;
        this.endsOnReload = builder.endsOnReload;
        this.reloadedMessage = builder.reloadedMessage;
    }

    /**
     * @return a new builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Makes a builder with the settings of this prompt, for a prompt that differs in some of them.
     *
     * @return a new builder
     */
    public Builder toBuilder() {
        var builder = new Builder();
        builder.message = this.message;
        builder.validator = this.validator;
        builder.cancelWord = this.cancelWord;
        builder.timeout = this.timeout;
        builder.cancelledMessage = this.cancelledMessage;
        builder.timedOutMessage = this.timedOutMessage;
        builder.emptyMessage = this.emptyMessage;
        builder.keepWhiteSpace = this.keepWhiteSpace;
        builder.endsOnReload = this.endsOnReload;
        builder.reloadedMessage = this.reloadedMessage;
        return builder;
    }

    /**
     * Gets the message that the prompt sends when it asks, and again after each answer that is not valid.
     *
     * @return the message given to {@link Builder#message(Object)}, else the text {@code prompt.ask} of the lang file
     *     of Atlantis with the cancel word of this prompt
     */
    public Object message() {
        if (this.message != null) {
            return this.message;
        }
        return Strings.Prompt.Ask.prefixed(Placeholders.CANCEL_WORD.with(TextUtils.escape(this.cancelWord)));
    }

    /**
     * @return the message given to {@link Builder#emptyMessage(Object)}, else the text {@code prompt.empty} of the lang
     *     file of Atlantis
     */
    private Object emptyMessage() {
        return this.emptyMessage != null ? this.emptyMessage : Strings.Prompt.Empty.warning();
    }

    /**
     * Checks if the prompt keeps the white space at the ends of an answer. See {@link Builder#keepWhiteSpace()}.
     *
     * @return {@code true} if the prompt keeps the white space
     */
    public boolean keepsWhiteSpace() {
        return this.keepWhiteSpace;
    }

    /**
     * Gets the word that ends the prompt without an answer. Case does not matter.
     *
     * @return the cancel word
     */
    public String cancelWord() {
        return this.cancelWord;
    }

    /**
     * Gets the time that the player has to answer.
     *
     * @return the time, or {@code null} for no limit
     */
    public @Nullable Duration timeout() {
        return this.timeout;
    }

    /**
     * Checks if the prompt ends when a config of its addon is read again. See {@link Builder#endsOnReload()}.
     *
     * @return {@code true} if the prompt ends on a reload
     */
    public boolean endsOnReload() {
        return this.endsOnReload;
    }

    /**
     * Gets the answer that the prompt gives for a typed text, with the same rules as a chat line: the cancel word,
     * the white space rule, the empty answer and the validator. Use it in tests of a prompt; it asks nobody.
     *
     * @param typed the text as the player types it
     * @return the answer that the answer callback gets, or {@code null} if the text cancels the prompt, is empty or is
     *     not valid
     */
    public @Nullable String answerTo(String typed) {
        if (typed.strip().equalsIgnoreCase(this.cancelWord)) {
            return null;
        }

        var quoted = this.keepWhiteSpace && ChatPrompt.isQuoted(typed);
        var answer = ChatPrompt.answerOf(typed, this.keepWhiteSpace);
        var empty = quoted ? answer.isEmpty() : answer.isBlank();
        return empty || this.validator.apply(answer) != null ? null : answer;
    }

    /**
     * Asks the player for a line. The prompt sends its message, and waits for the next chat line of the player.
     *
     * @param player the player
     * @param onAnswer gets the valid answer, without the spaces at its ends unless the prompt keeps white space
     */
    public void ask(ServerPlayer player, Consumer<String> onAnswer) {
        this.ask(player, onAnswer, reason -> {});
    }

    /**
     * Asks the player for a line. The prompt sends its message, and waits for the next chat line of the player.
     *
     * @param player the player
     * @param onAnswer gets the valid answer, without the spaces at its ends unless the prompt keeps white space
     * @param onEnd runs when the prompt ends without an answer, with the reason
     */
    public void ask(ServerPlayer player, Consumer<String> onAnswer, Consumer<EndReason> onEnd) {
        var reference = PlayerReference.get(player);
        this.ask(player.getUUID(), message -> MessageUtils.send(message, reference), AddonOwnership.callerAddon(), onAnswer, onEnd);
    }

    /**
     * Asks the player each prompt in order. Each prompt asks when the one before it has a valid answer.
     *
     * @param player the player
     * @param prompts the prompts
     * @param onAnswers gets the answers, in the order of the prompts
     * @param onEnd runs when a prompt ends without an answer, with the reason. Then the later prompts do not ask.
     */
    public static void askAll(ServerPlayer player, List<ChatPrompt> prompts, Consumer<List<String>> onAnswers, Consumer<EndReason> onEnd) {
        var reference = PlayerReference.get(player);
        ChatPrompt.askFrom(player.getUUID(), message -> MessageUtils.send(message, reference), AddonOwnership.callerAddon(), List.copyOf(prompts), new ArrayList<>(), onAnswers, onEnd);
    }

    /**
     * Checks if a prompt waits for an answer of the player.
     *
     * @param player the UUID of the player
     * @return {@code true} if a prompt waits
     */
    public static boolean isWaiting(UUID player) {
        return PENDING.containsKey(player);
    }

    /**
     * Gives an answer to the prompt of the player, as a chat line does. Use it for a command of your own that takes
     * the answer.
     *
     * @param player the UUID of the player
     * @param text the answer
     * @return {@code true} if a prompt waits for an answer of the player
     */
    public static boolean answer(UUID player, String text) {
        var pending = PENDING.get(player);
        if (pending == null) {
            return false;
        }

        var joined = pending.join(text);
        var prompt = pending.prompt;
        if (joined.strip().equalsIgnoreCase(prompt.cancelWord)) {
            ChatPrompt.end(player, pending, EndReason.CANCELLED, prompt.cancelledMessage.get());
            return true;
        }

        var quoted = prompt.keepWhiteSpace && ChatPrompt.isQuoted(joined);
        var answer = ChatPrompt.answerOf(joined, prompt.keepWhiteSpace);
        var empty = quoted ? answer.isEmpty() : answer.isBlank();
        var error = empty ? prompt.emptyMessage() : prompt.validator.apply(answer);
        if (error != null) {
            pending.clearParts();
            pending.extend();
            pending.reply.accept(error);
            pending.reply.accept(prompt.message());
            return true;
        }

        if (PENDING.remove(player, pending)) {
            ChatPrompt.run(() -> pending.onAnswer.accept(answer));
        }
        return true;
    }

    /**
     * Gets the answer from the typed text. Without {@code keepWhiteSpace}, it is the text without the white space at
     * its ends. With it, it is the text between the double quotes of a quoted text, else the text as typed.
     *
     * @param text the typed text, with its parts
     * @param keepWhiteSpace {@code true} if the prompt keeps white space
     * @return the answer
     */
    @VisibleForTesting
    static String answerOf(String text, boolean keepWhiteSpace) {
        if (!keepWhiteSpace) {
            return text.strip();
        }

        if (ChatPrompt.isQuoted(text)) {
            var stripped = text.strip();
            return stripped.substring(1, stripped.length() - 1);
        }

        return text;
    }

    /**
     * Checks if a text, without the white space at its ends, starts and ends with a double quote.
     *
     * @param text the text
     * @return {@code true} if the text is quoted
     */
    private static boolean isQuoted(String text) {
        var stripped = text.strip();
        return stripped.length() >= 2 && stripped.startsWith("\"") && stripped.endsWith("\"");
    }

    /**
     * Ends the prompt of the player without an answer, with {@link EndReason#CANCELLED}.
     *
     * @param player the UUID of the player
     * @return {@code true} if a prompt waited
     */
    public static boolean cancel(UUID player) {
        var pending = PENDING.get(player);
        if (pending == null) {
            return false;
        }

        ChatPrompt.end(player, pending, EndReason.CANCELLED, pending.prompt.cancelledMessage.get());
        return true;
    }

    /**
     * Ends each prompt that an addon asked, with {@link EndReason#RELOADED} and the reloaded message of the prompt.
     * Call it when an answer would change objects that are no longer in use, for example in a reload of your own. The
     * prompts of editor pages end by themselves when a config of the addon is read again, and every prompt of an addon
     * ends without a callback at its teardown.
     *
     * @param addonId the ID of the addon
     * @return the number of prompts that ended
     */
    public static int cancelOwnedBy(String addonId) {
        return ChatPrompt.endOwnedBy(addonId, false);
    }

    /**
     * Ends the prompts that an addon asked, with {@link EndReason#RELOADED}.
     *
     * @param addonId the ID of the addon
     * @param reloadOnly {@code true} to end only the prompts that end on a reload
     * @return the number of prompts that ended
     */
    @VisibleForTesting
    static int endOwnedBy(String addonId, boolean reloadOnly) {
        var count = 0;
        for (var entry : PENDING.entrySet()) {
            var pending = entry.getValue();
            if (addonId.equals(pending.owner) && (!reloadOnly || pending.prompt.endsOnReload) && ChatPrompt.end(entry.getKey(), pending, EndReason.RELOADED, pending.prompt.reloadedMessage.get())) {
                count++;
            }
        }

        return count;
    }

    /**
     * Registers the listeners of the prompts. Only the first call has an effect.
     */
    @ApiStatus.Internal
    public static void register() {
        if (REGISTERED.getAndSet(true)) {
            return;
        }

        Mods.modLoader().event(UEvent.CHAT).listen(UEvent.Priority.HIGHEST, payload -> ChatPrompt.answer(payload.player().getUUID(), payload.text()) ? InteractionResult.FAIL : InteractionResult.PASS);
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            ChatPrompt.endWith(payload.player().getUUID(), EndReason.LOGGED_OUT);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> {
            ChatPrompt.expire(System.nanoTime());
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.READ_CONFIG).listen(payload -> {
            var config = payload.config();
            if (config != null) {
                var owner = config.owner();
                var type = config.classes().getConfigurationClass();
                ChatPrompt.onServerThread(() -> ChatPrompt.onRead(owner, type));
            }

            return InteractionResult.PASS;
        });
    }

    /**
     * Ends the prompt of a player when an Atlantis page opened for the player. A page that is built but never shows ends
     * no prompt. Call it on the server thread.
     *
     * @param player the UUID of the player
     */
    @ApiStatus.Internal
    public static void onPageOpened(UUID player) {
        ChatPrompt.endWith(player, EndReason.PAGE_OPENED);
    }

    /**
     * Ends the prompts of an addon that end on a reload, after a read of a config of the addon. A read of player data
     * is no reload, so it ends none.
     *
     * @param owner the ID of the mod or addon that owns the config
     * @param type the class of the config
     * @return the number of prompts that ended
     */
    @VisibleForTesting
    static int onRead(String owner, Class<?> type) {
        if (PlayerData.class.isAssignableFrom(type)) {
            return 0;
        }
        return ChatPrompt.endOwnedBy(owner, true);
    }

    /**
     * Makes the {@code prompt} sub-command of {@code /atlantis}: {@code answer <text>}, {@code append <text>} and
     * {@code cancel}. Every player can use it.
     *
     * @return the node
     */
    @ApiStatus.Internal
    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("prompt")
                .requires(CommandUtils.requiresPlayer("atlantis.command.prompt", PermissionDefault.ALL))
                .then(Commands.literal("answer").then(Commands.argument(TEXT, StringArgumentType.greedyString()).executes(context -> ChatPrompt.fromCommand(context, false))))
                .then(Commands.literal("append").then(Commands.argument(TEXT, StringArgumentType.greedyString()).executes(context -> ChatPrompt.fromCommand(context, true))))
                .then(Commands.literal("cancel").executes(context -> {
                    var player = context.getSource().getPlayer();
                    if (player == null || !ChatPrompt.cancel(player.getUUID())) {
                        MessageUtils.send(Strings.Prompt.NotWaiting.warning(), context.getSource());
                        return 0;
                    }
                    return 1;
                }));
    }

    /**
     * Ends the prompts that are past their time. The game calls it each tick.
     *
     * @param nowNanos the current time, from {@link System#nanoTime()}
     */
    @VisibleForTesting
    static void expire(long nowNanos) {
        for (var entry : PENDING.entrySet()) {
            var pending = entry.getValue();
            if (pending.isExpired(nowNanos)) {
                ChatPrompt.end(entry.getKey(), pending, EndReason.TIMED_OUT, pending.prompt.timedOutMessage.get());
            }
        }
    }

    /**
     * Ends the prompt of the player without a message.
     *
     * @param player the UUID of the player
     * @param reason the reason
     */
    @VisibleForTesting
    static void endWith(UUID player, EndReason reason) {
        var pending = PENDING.get(player);
        if (pending != null) {
            ChatPrompt.end(player, pending, reason, null);
        }
    }

    /**
     * Removes every prompt. Use only in tests.
     */
    @VisibleForTesting
    static void clearForTesting() {
        PENDING.clear();
    }

    /**
     * Asks the player. A prompt that waits for the player ends with {@link EndReason#REPLACED}.
     *
     * @param player the UUID of the player
     * @param reply sends a message to the player
     * @param owner the ID of the addon that asks, or {@code null}
     * @param onAnswer gets the valid answer
     * @param onEnd runs when the prompt ends without an answer
     */
    @VisibleForTesting
    void ask(UUID player, Consumer<Object> reply, @Nullable String owner, Consumer<String> onAnswer, Consumer<EndReason> onEnd) {
        var pending = new Pending(this, reply, owner, onAnswer, onEnd);
        var old = PENDING.put(player, pending);
        if (old != null) {
            ChatPrompt.run(() -> old.onEnd.accept(EndReason.REPLACED));
        }

        if (owner != null) {
            var context = AddonContext.of(owner);
            if (HOOKED.add(context)) {
                context.record(() -> PENDING.values().removeIf(it -> owner.equals(it.owner)));
            }
        }

        reply.accept(this.message());
    }

    /**
     * Asks the prompt at the index of the list, and the next ones after each answer.
     *
     * @param player the UUID of the player
     * @param reply sends a message to the player
     * @param owner the ID of the addon that asks, or {@code null}
     * @param prompts the prompts
     * @param answers the answers so far
     * @param onAnswers gets all answers
     * @param onEnd runs when a prompt ends without an answer
     */
    @VisibleForTesting
    static void askFrom(UUID player, Consumer<Object> reply, @Nullable String owner, List<ChatPrompt> prompts, List<String> answers, Consumer<List<String>> onAnswers, Consumer<EndReason> onEnd) {
        if (answers.size() >= prompts.size()) {
            onAnswers.accept(List.copyOf(answers));
            return;
        }

        prompts.get(answers.size()).ask(player, reply, owner, answer -> {
            answers.add(answer);
            ChatPrompt.askFrom(player, reply, owner, prompts, answers, onAnswers, onEnd);
        }, onEnd);
    }

    /**
     * Removes the prompt, sends the message and runs the end callback with the reason.
     *
     * @param player the UUID of the player
     * @param pending the prompt
     * @param reason the reason
     * @param message the message to send, or {@code null} for none
     * @return {@code true} if the prompt still waited
     */
    private static boolean end(UUID player, Pending pending, EndReason reason, @Nullable Object message) {
        if (!PENDING.remove(player, pending)) {
            return false;
        }

        if (message != null) {
            pending.reply.accept(message);
        }

        ChatPrompt.run(() -> pending.onEnd.accept(reason));
        return true;
    }

    /**
     * Gives the text of a command to the prompt of the player, or adds it as a part.
     *
     * @param context the context of the command
     * @param append adds the text as a part, and waits for more
     * @return {@code 1} if a prompt waits, else {@code 0}
     */
    private static int fromCommand(CommandContext<CommandSourceStack> context, boolean append) {
        var player = context.getSource().getPlayer();
        var text = StringArgumentType.getString(context, TEXT);
        var pending = player == null ? null : PENDING.get(player.getUUID());
        if (pending == null) {
            MessageUtils.send(Strings.Prompt.NotWaiting.warning(), context.getSource());
            return 0;
        }

        if (append) {
            pending.append(text);
            pending.extend();
            MessageUtils.send(Strings.Prompt.PartAdded.prefixed(), context.getSource());
            return 1;
        }

        ChatPrompt.answer(player.getUUID(), text);
        return 1;
    }

    /**
     * Runs a callback and logs its exception.
     *
     * @param callback the callback
     */
    private static void run(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException e) {
            AtlantisLogger.error("A callback of a chat prompt failed", e);
        }
    }

    /**
     * Runs the task on the server thread, or at once if no server runs.
     *
     * @param task the task
     */
    private static void onServerThread(Runnable task) {
        var server = ServerUtils.server();
        if (server == null) {
            task.run();
            return;
        }

        server.execute(task);
    }

    /**
     * Why a prompt ended without an answer.
     */
    public enum EndReason {
        /**
         * The player typed the cancel word or {@code /atlantis prompt cancel}, or code called {@link #cancel(UUID)}.
         */
        CANCELLED,
        /**
         * The time to answer ran out.
         */
        TIMED_OUT,
        /**
         * A new prompt asked the player.
         */
        REPLACED,
        /**
         * A page opened for the player.
         */
        PAGE_OPENED,
        /**
         * The player logged out.
         */
        LOGGED_OUT,
        /**
         * A config of the addon that asked was read again, for a prompt that ends on a reload, or the addon called
         * {@link #cancelOwnedBy(String)}. The answer would change objects that are no longer in use, so do not open
         * the old page again.
         */
        RELOADED
    }

    /**
     * Builds a {@link ChatPrompt}. A message that the addon does not set is a text of the lang file of Atlantis, read
     * when the prompt sends it: {@code prompt.ask}, {@code prompt.cancelled}, {@code prompt.timed_out},
     * {@code prompt.empty} and {@code prompt.reloaded}.
     */
    public static final class Builder {

        private @Nullable Object message;
        private Function<String, @Nullable Object> validator = text -> null;
        private String cancelWord = "cancel";
        private @Nullable Duration timeout = Duration.ofMinutes(5);
        private Supplier<@Nullable Object> cancelledMessage = () -> Strings.Prompt.Cancelled.prefixed();
        private Supplier<@Nullable Object> timedOutMessage = () -> Strings.Prompt.TimedOut.warning();
        private @Nullable Object emptyMessage;
        private boolean keepWhiteSpace;
        private boolean endsOnReload;
        private Supplier<@Nullable Object> reloadedMessage = () -> Strings.Prompt.Reloaded.prefixed();

        /**
         * Creates a builder with the defaults.
         */
        private Builder() {}

        /**
         * Ends the prompt with {@link EndReason#RELOADED} when a config of the addon that asks is read again, for
         * example at a reload. Use it when the answer changes an object of a config. The prompts of editor pages
         * always end on a reload.
         *
         * @return this builder
         */
        public Builder endsOnReload() {
            this.endsOnReload = true;
            return this;
        }

        /**
         * @param reloadedMessage the message when the prompt ends with {@link EndReason#RELOADED}, or {@code null}
         *     for none
         * @return this builder
         */
        public Builder reloadedMessage(@Nullable Object reloadedMessage) {
            this.reloadedMessage = () -> reloadedMessage;
            return this;
        }

        /**
         * Keeps the white space at the ends of the answer, for a text that can start or end with a space. The chat of
         * a client removes the spaces at the ends of a line and joins runs of spaces, so the player puts the text in
         * double quotes: {@code "Hello "} gives {@code Hello } with its space. A text without quotes stays as it is,
         * and the cancel word still cancels. Tell the player about the quotes in the message.
         *
         * @return this builder
         */
        public Builder keepWhiteSpace() {
            this.keepWhiteSpace = true;
            return this;
        }

        /**
         * @param message the message that asks, sent when the prompt asks and again after an answer that is not valid.
         *     Name the cancel word in it.
         * @return this builder
         */
        public Builder message(Object message) {
            this.message = message;
            return this;
        }

        /**
         * @param validator gets each answer, and gives the error message for an answer that is not valid, or
         *     {@code null} for a valid answer. After an error, the prompt asks again. Put the answer through
         *     {@code TextUtils.escape} before it goes into the error message.
         * @return this builder
         */
        public Builder validator(Function<String, @Nullable Object> validator) {
            this.validator = validator;
            return this;
        }

        /**
         * Adds a check after the validator: an answer must pass the validator, and then this check.
         *
         * @param validator gives the error message for an answer that is not valid, or {@code null} for a valid
         *     answer
         * @return this builder
         */
        public Builder andValidator(Function<String, @Nullable Object> validator) {
            var first = this.validator;
            this.validator = text -> {
                var error = first.apply(text);
                return error != null ? error : validator.apply(text);
            };
            return this;
        }

        /**
         * @param cancelWord the answer that ends the prompt with {@link EndReason#CANCELLED}, without case. The
         *     default is {@code cancel}.
         * @return this builder
         */
        public Builder cancelWord(String cancelWord) {
            this.cancelWord = cancelWord;
            return this;
        }

        /**
         * @param timeout the time to answer, or {@code null} for no limit. The default is five minutes. A wrong
         *     answer and each part start the time again.
         * @return this builder
         */
        public Builder timeout(@Nullable Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /**
         * @param cancelledMessage the message after a cancel, or {@code null} for none
         * @return this builder
         */
        public Builder cancelledMessage(@Nullable Object cancelledMessage) {
            this.cancelledMessage = () -> cancelledMessage;
            return this;
        }

        /**
         * @param timedOutMessage the message when the time runs out, or {@code null} for none
         * @return this builder
         */
        public Builder timedOutMessage(@Nullable Object timedOutMessage) {
            this.timedOutMessage = () -> timedOutMessage;
            return this;
        }

        /**
         * @param emptyMessage the message for an empty answer, after which the prompt asks again
         * @return this builder
         */
        public Builder emptyMessage(Object emptyMessage) {
            this.emptyMessage = emptyMessage;
            return this;
        }

        /**
         * @return the prompt, which can ask many players
         */
        public ChatPrompt build() {
            return new ChatPrompt(this);
        }
    }

    /**
     * Holds a prompt that waits for one player.
     */
    private static final class Pending {

        private final ChatPrompt prompt;
        private final Consumer<Object> reply;
        private final @Nullable String owner;
        private final Consumer<String> onAnswer;
        private final Consumer<EndReason> onEnd;
        private final List<String> parts = new ArrayList<>();
        private volatile long deadline;

        /**
         * Creates the state, with the time to answer from now.
         *
         * @param prompt the prompt
         * @param reply sends a message to the player
         * @param owner the ID of the addon that asks, or {@code null}
         * @param onAnswer gets the valid answer
         * @param onEnd runs when the prompt ends without an answer
         */
        private Pending(ChatPrompt prompt, Consumer<Object> reply, @Nullable String owner, Consumer<String> onAnswer, Consumer<EndReason> onEnd) {
            this.prompt = prompt;
            this.reply = reply;
            this.owner = owner;
            this.onAnswer = onAnswer;
            this.onEnd = onEnd;
            this.extend();
        }

        /**
         * Starts the time to answer again.
         */
        private void extend() {
            this.deadline = this.prompt.timeout == null ? Long.MAX_VALUE : System.nanoTime() + this.prompt.timeout.toNanos();
        }

        /**
         * @param nowNanos the current time
         * @return {@code true} if the time to answer ran out
         */
        private boolean isExpired(long nowNanos) {
            return this.prompt.timeout != null && nowNanos - this.deadline > 0;
        }

        /**
         * @param part a part of a long answer
         */
        private synchronized void append(String part) {
            this.parts.add(part.strip());
        }

        /**
         * Removes the parts.
         */
        private synchronized void clearParts() {
            this.parts.clear();
        }

        /**
         * @param last the last part
         * @return the parts and the last part, joined with spaces
         */
        private synchronized String join(String last) {
            if (this.parts.isEmpty()) {
                return last;
            }

            var all = new ArrayList<>(this.parts);
            all.add(last.strip());
            return String.join(" ", all);
        }
    }
}
