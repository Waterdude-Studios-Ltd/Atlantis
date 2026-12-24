package de.waterdu.atlantis.network.internal.decode;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Measures the time of one serverbound decode, and ends the decode after the longest time that one message or packet can
 * take ({@link WorkRate}). A client can write a small value that a codec reads for minutes, for example nested separators
 * of NBT contents, which vanilla reads twice at each level. The time covers each such value, also one that is not known.
 * <p>
 * The code that reads the value tells its steps to {@link #step(long)}, which looks at the clock after each
 * {@link #STEPS_PER_CHECK} steps. Work inside one call of a codec cannot be stopped, so the other limits hold only the
 * calls of vanilla that can take long: the parse of one string, the text of many errors, and the tooltip of block tags.
 * For a message they are counts. For a packet of vanilla on a network thread, such a call must fit into the time that the
 * packet has left, with a price for each part that is a little above the measured one ({@link #isLongCall}).
 */
@NullMarked
public final class DecodeWork {

    /**
     * The steps between two looks at the clock. A look takes less than a microsecond, and a step takes 10 to 30
     * nanoseconds, or some microseconds if a codec makes an exception.
     */
    static final int STEPS_PER_CHECK = 512;

    /**
     * The most numbers with at least three digits in a string that can hold SNBT. The parser of SNBT makes an exception
     * for each number that is too large for its type, such as {@code 999b}, and one string is parsed in one call.
     */
    static final int MAX_LONG_NUMBERS = 300;

    /**
     * The most characters that vanilla copies to make one text of all errors of a value. It copies the text again for
     * each element of a list, so the time grows with the square of the length of the list.
     */
    static final long MAX_ERROR_CHARACTERS = 400_000_000L;

    /**
     * The most blocks in the block tags of a message. The list of the blocks that an item can break or be placed on
     * makes a tooltip in one call, which looks at each block of each tag.
     */
    static final long MAX_TAG_BLOCKS = 4_000_000L;

    /**
     * The time that a player head whose profile is not complete takes from the player for a message with the default settings.
     * Vanilla looks the profile up on the threads that also make chunks, and waits there for the reply of Mojang.
     * {@link WorkRate} gives the price for the settings of the server.
     */
    static final long PROFILE_NANOS = TimeUnit.MILLISECONDS.toNanos(3);

    /**
     * How many lookups cost as much as an invalid selector. Vanilla writes a line to the log for it, so this limits the lines
     * to 50 at once and about 3 each second.
     */
    static final int LOOKUPS_PER_LOG_LINE = 4;

    private static final ThreadLocal<@Nullable DecodeWork> CURRENT = new ThreadLocal<>();

    /**
     * The time to copy one character of the text of the errors, in picoseconds. It is that of a text with characters outside
     * Latin-1, which takes two bytes for each character.
     */
    static final long ERROR_CHARACTER_PICOS = 200L;

    /**
     * The time for one block of a block tag, in picoseconds.
     */
    static final long TAG_BLOCK_PICOS = 9_000L;

    /**
     * The time for one long number in SNBT, in picoseconds.
     */
    static final long LONG_NUMBER_PICOS = 50_000_000L;

    private static final long PICOS_PER_NANO = 1_000L;

    private static final long ESTIMATE_STEP_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    private static final int BYTES_PER_STEP = 256;

    private static final int ERROR_LENGTH = 64;

    private static final int CHARACTERS_PER_STEP = 8;

    private static final int BYTES_PER_LIST_STEP = 1_024;

    private final LongSupplier clock;

    private final long maxNanos;

    private final DecodeKind kind;

    private final long lookupNanos;

    private final int listSteps;

    private final long start;

    private long steps;

    private long charged;

    private long characters;

    private long errorCharacters;

    private long tagBlocks;

    private long nextEstimate = ESTIMATE_STEP_NANOS;

    private int lastIndex;

    private boolean errorTexts = true;

    private boolean finished;

    /**
     * Starts the time of the decode of a message.
     *
     * @param clock gives the time in nanoseconds, from any fixed origin
     * @param bytes the bytes that the decode can read
     * @param maxNanos the longest time of the decode, in nanoseconds of the clock
     */
    DecodeWork(LongSupplier clock, int bytes, long maxNanos) {
        this(clock, bytes, maxNanos, DecodeKind.MESSAGE, PROFILE_NANOS);
    }

    /**
     * Starts the time of a decode.
     *
     * @param clock gives the time in nanoseconds, from any fixed origin
     * @param bytes the bytes that the decode can read
     * @param maxNanos the longest time of the decode, in nanoseconds of the clock
     * @param kind what the decode reads
     * @param lookupNanos the time that a player head without a complete profile takes from the player, in nanoseconds
     */
    DecodeWork(LongSupplier clock, int bytes, long maxNanos, DecodeKind kind, long lookupNanos) {
        this.clock = clock;
        this.maxNanos = maxNanos;
        this.kind = kind;
        this.lookupNanos = lookupNanos;
        this.listSteps = 1 + bytes / BYTES_PER_LIST_STEP;
        this.start = clock.getAsLong();
    }

    /**
     * Makes the counter of a decode whose time has no limit. The counted limits hold.
     *
     * @param bytes the bytes that the decode can read
     * @return the counter
     */
    public static DecodeWork unlimited(int bytes) {
        return new DecodeWork(() -> 0L, bytes, Long.MAX_VALUE);
    }

    /**
     * Counts steps of the decode, and looks at the clock from time to time.
     *
     * @param count the number of steps
     * @throws OverworkException if the decode takes longer than its longest time. Each later call can throw too.
     */
    public void step(long count) {
        this.steps += count;
        if (this.steps < STEPS_PER_CHECK || this.finished) {
            return;
        }

        if (this.clock.getAsLong() - this.start > this.maxNanos) {
            throw this.kind.tooLong();
        }

        this.steps = 0L;
    }

    /**
     * Counts a look at the registries, and the bytes that the decode read since the last one. A component that is NBT can hold
     * many bytes that no other step shows.
     *
     * @param index the reader index of the buffer of the decode
     */
    void stepBytes(int index) {
        var bytes = Math.max(0, index - this.lastIndex);
        this.lastIndex = index;
        this.step(1L + bytes / BYTES_PER_STEP);
    }

    /**
     * Counts the steps of a string or an array that the decode reads or copies.
     *
     * @param length the number of characters or numbers
     */
    void stepText(int length) {
        this.characters += length;
        this.step(1L + length / CHARACTERS_PER_STEP);
    }

    /**
     * Counts a list that the check of a stack makes. Vanilla hashes the content of a bundle or container before it makes
     * the list of its stacks, so with nested stacks it hashes the innermost content once for each level. The larger the
     * message is, the more steps a list counts.
     */
    void stepList() {
        this.step(this.listSteps);
    }

    /**
     * Takes time from the player for an effect that the time of the decode does not show, such as a line in the log.
     *
     * @param nanos the time in nanoseconds
     * @throws OverworkException if the decode charged more than {@link DecodeKind#maxLookups()} lookups cost
     */
    public void charge(long nanos) {
        this.charged += nanos;
        if (this.charged > this.kind.maxLookups() * this.lookupNanos && !this.finished) {
            throw this.kind.tooManyEffects();
        }
    }

    /**
     * Takes the time for a line in the log from the player, which vanilla writes for an invalid selector.
     *
     * @throws OverworkException if the decode charged more than {@link DecodeKind#maxLookups()} lookups cost
     */
    void chargeLogLine() {
        this.charge(LOOKUPS_PER_LOG_LINE * this.lookupNanos);
    }

    /**
     * Runs a read of item stacks, in which each player head whose profile is not complete takes time from the player.
     *
     * @param read reads the stacks
     * @param <T> the type of the result
     * @return the result
     */
    <T> T readStacks(Supplier<T> read) {
        var enclosing = CURRENT.get();
        CURRENT.set(this);
        try {
            return read.get();
        } finally {
            if (enclosing == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(enclosing);
            }
        }
    }

    /**
     * Takes the time for a profile from the player whose stacks this thread reads, if it reads any. Vanilla starts the
     * lookup while it makes the stack, so this must run before.
     *
     * @throws OverworkException if the decode charged more than {@link DecodeKind#maxLookups()} lookups cost
     */
    static void beforeProfileLookup() {
        var work = CURRENT.get();
        if (work != null) {
            work.charge(work.lookupNanos);
        }
    }

    /**
     * Counts the characters of the text of a tag, if this thread reads the stacks of a player.
     *
     * @param text the text of the tag
     * @throws OverworkException if the decode takes too long
     */
    static void afterTagText(String text) {
        var work = CURRENT.get();
        if (work != null) {
            work.step(1L + text.length() / CHARACTERS_PER_STEP);
        }
    }

    /**
     * @return what the decode reads
     */
    DecodeKind kind() {
        return this.kind;
    }

    /**
     * Counts an element of a list or map. Vanilla puts the errors of a value of a stack into one text.
     *
     * @param index the index of the element in its list or map
     * @param start what {@link #characters()} gave before the first element
     * @throws OverworkException if the text could take too long
     */
    void element(int index, long start) {
        this.step(1L);
        if (!this.errorTexts) {
            return;
        }

        this.errorCharacters += (long) ERROR_LENGTH * index + this.characters - start;
        if (this.isLongCall(this.errorCharacters, MAX_ERROR_CHARACTERS, ERROR_CHARACTER_PICOS)) {
            throw this.kind.longCall("A value of the %s has too many elements in a list.", true, "");
        }
    }

    /**
     * Starts a new value, whose errors do not go into the text of the errors before it.
     */
    void startValue() {
        this.step(1L);
        this.errorTexts = true;
        this.errorCharacters = 0L;
        this.nextEstimate = ESTIMATE_STEP_NANOS;
    }

    /**
     * Starts a new value whose reader makes no text of its errors, so the length of its lists has no limit.
     */
    void startValueWithoutErrorText() {
        this.startValue();
        this.errorTexts = false;
    }

    /**
     * Counts the blocks of a block tag.
     *
     * @param blocks the most blocks that the tag can hold
     * @throws OverworkException if the tooltip of the tags could take too long
     */
    void tag(int blocks) {
        this.tagBlocks += blocks;
        if (this.isLongCall(this.tagBlocks, MAX_TAG_BLOCKS, TAG_BLOCK_PICOS)) {
            throw this.kind.longCall("The %s names too many block tags.", true, "");
        }
    }

    /**
     * Counts the steps of a string that a codec can parse as SNBT or JSON, which is one with a brace.
     *
     * @param string the string
     * @throws OverworkException if it has too many long numbers, or the decode takes too long.
     *     It is no bad frame, because the string can be a plain text, which no codec parses.
     */
    void stepParse(String string) {
        if (string.indexOf('{') < 0) {
            return;
        }

        this.step(string.length());
        this.nextEstimate = ESTIMATE_STEP_NANOS;

        var count = 0;
        var digits = 0;
        for (var i = 0; i < string.length(); i++) {
            var character = string.charAt(i);
            digits = character >= '0' && character <= '9' ? digits + 1 : 0;
            if (digits == 3 && this.isLongCall(++count, MAX_LONG_NUMBERS, LONG_NUMBER_PICOS)) {
                throw this.kind.longCall("A text of the %s has a brace and too many long numbers.", false,
                    " Send the text in parts, or without the brace.");
            }
        }
    }

    /**
     * Checks if one call of vanilla could take too long. The limit of a message is a count. A packet on a network thread must
     * have the time for the call left, and the clock is read once for each millisecond that the call can take.
     *
     * @param amount the parts that the call looks at
     * @param messageLimit the most parts in a message
     * @param picos the time for one part, in picoseconds
     * @return {@code true} if the decode must end before the call
     */
    private boolean isLongCall(long amount, long messageLimit, long picos) {
        if (this.finished) {
            return false;
        }

        if (this.kind != DecodeKind.ITEM_PACKET) {
            return amount > messageLimit;
        }

        var estimate = amount * picos / PICOS_PER_NANO;
        if (estimate < this.nextEstimate) {
            return false;
        }

        this.nextEstimate = estimate + ESTIMATE_STEP_NANOS;
        return this.clock.getAsLong() - this.start + estimate > this.maxNanos;
    }

    /**
     * Ends the limits, so that a value that keeps the ops of the decode can use them later.
     */
    public void finish() {
        this.finished = true;
    }

    /**
     * @return the characters that the decode read
     */
    long characters() {
        return this.characters;
    }

    /**
     * @return the time since the start of the decode and the time that was charged, in nanoseconds
     */
    long nanos() {
        return this.clock.getAsLong() - this.start + this.charged;
    }
}
