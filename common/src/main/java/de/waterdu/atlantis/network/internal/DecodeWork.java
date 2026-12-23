package de.waterdu.atlantis.network.internal;

import org.jspecify.annotations.NullMarked;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Measures the time of one serverbound decode, and ends the decode after the longest time that one message can take
 * ({@link de.waterdu.atlantis.Settings#getNetworkDecodeMessageMillis()}). A client can write a small value that a codec
 * reads for minutes, for example nested separators of NBT contents, which vanilla reads twice at each level. The time
 * covers each such value, also one that is not known.
 * <p>
 * The code that reads the value tells its steps to {@link #step(long)}, which looks at the clock after each
 * {@link #STEPS_PER_CHECK} steps. Work inside one call of a codec cannot be stopped, so the other limits hold only the
 * calls of vanilla that can take long: the parse of one string, the text of many errors, and the tooltip of block tags.
 */
@NullMarked
final class DecodeWork {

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
     * The time that an invalid selector takes from the player. Vanilla writes a line to the log for it, so this limits the
     * lines, with the default settings to 25 at once and 3 each second.
     */
    static final long LOG_LINE_NANOS = TimeUnit.MILLISECONDS.toNanos(12);

    /**
     * The time that a player head whose profile is not complete takes from the player. Vanilla looks the profile up on the
     * threads that also make chunks, and waits there for the reply of Mojang.
     */
    static final long PROFILE_NANOS = TimeUnit.MILLISECONDS.toNanos(1);

    /**
     * The most time that a decode can take from the player with {@link #charge(long)}.
     */
    static final long MAX_CHARGED_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private static final String NO_SETTING = "No setting changes this limit.";

    private static final int ERROR_LENGTH = 64;

    private static final int CHARACTERS_PER_STEP = 8;

    private static final int BYTES_PER_LIST_STEP = 1_024;

    private final LongSupplier clock;

    private final long maxNanos;

    private final int listSteps;

    private final long start;

    private long steps;

    private long charged;

    private long characters;

    private long errorCharacters;

    private long tagBlocks;

    private boolean errorTexts = true;

    private boolean finished;

    /**
     * Starts the time of a decode.
     *
     * @param clock gives the time in nanoseconds, from any fixed origin
     * @param bytes the bytes that the decode can read
     * @param maxNanos the longest time of the decode, in nanoseconds of the clock
     */
    DecodeWork(LongSupplier clock, int bytes, long maxNanos) {
        this.clock = clock;
        this.maxNanos = maxNanos;
        this.listSteps = 1 + bytes / BYTES_PER_LIST_STEP;
        this.start = clock.getAsLong();
    }

    /**
     * Makes the counter of a decode whose time has no limit. The counted limits hold.
     *
     * @param bytes the bytes that the decode can read
     * @return the counter
     */
    static DecodeWork unlimited(int bytes) {
        return new DecodeWork(() -> 0L, bytes, Long.MAX_VALUE);
    }

    /**
     * Counts steps of the decode, and looks at the clock from time to time.
     *
     * @param count the number of steps
     * @throws OverworkException if the decode takes longer than its longest time. Each later call can throw too.
     */
    void step(long count) {
        this.steps += count;
        if (this.steps < STEPS_PER_CHECK || this.finished) {
            return;
        }

        if (this.clock.getAsLong() - this.start > this.maxNanos) {
            throw new OverworkException("The message takes too long to decode. Send less in one message.",
                "If the addon needs more, raise network_decode_message_millis in atlantis.aon.");
        }

        this.steps = 0L;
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
     * @throws OverworkException if the decode charged more than {@link #MAX_CHARGED_NANOS}
     */
    void charge(long nanos) {
        this.charged += nanos;
        if (this.charged > MAX_CHARGED_NANOS && !this.finished) {
            throw new OverworkException("The message has too many invalid selectors or player heads without a complete profile.",
                NO_SETTING + " The addon must send valid selectors and complete profiles.");
        }
    }

    /**
     * Counts an element of a list or map. Vanilla puts the errors of a value of a stack into one text.
     *
     * @param index the index of the element in its list or map
     * @param start what {@link #characters()} gave before the first element
     * @throws OverworkException if the text could take longer than {@link #MAX_ERROR_CHARACTERS} explains
     */
    void element(int index, long start) {
        this.step(1L);
        if (!this.errorTexts) {
            return;
        }

        this.errorCharacters += (long) ERROR_LENGTH * index + this.characters - start;
        if (this.errorCharacters > MAX_ERROR_CHARACTERS && !this.finished) {
            throw new OverworkException("A value of the message has too many elements in a list. Send less in one message.", NO_SETTING);
        }
    }

    /**
     * Starts a new value, whose errors do not go into the text of the errors before it.
     */
    void startValue() {
        this.step(1L);
        this.errorTexts = true;
        this.errorCharacters = 0L;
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
     * @throws OverworkException if the tags of the message can hold more than {@link #MAX_TAG_BLOCKS}
     */
    void tag(int blocks) {
        this.tagBlocks += blocks;
        if (this.tagBlocks > MAX_TAG_BLOCKS && !this.finished) {
            throw new OverworkException("The message names too many block tags. Send less in one message.", NO_SETTING);
        }
    }

    /**
     * Counts the steps of a string that a codec can parse as SNBT or JSON, which is one with a brace.
     *
     * @param string the string
     * @throws OverworkException if it has more than {@link #MAX_LONG_NUMBERS} long numbers, or the decode takes too long.
     *     It is no bad frame, because the string can be a plain text, which no codec parses.
     */
    void stepParse(String string) {
        if (string.indexOf('{') < 0) {
            return;
        }

        this.step(string.length());

        var count = 0;
        var digits = 0;
        for (var i = 0; i < string.length(); i++) {
            var character = string.charAt(i);
            digits = character >= '0' && character <= '9' ? digits + 1 : 0;
            if (digits == 3 && ++count > MAX_LONG_NUMBERS && !this.finished) {
                throw new OverworkException("A text of the message has a brace and more than " + MAX_LONG_NUMBERS + " long numbers.",
                    NO_SETTING + " Send the text in parts, or without the brace.");
            }
        }
    }

    /**
     * Ends the limits, so that a value that keeps the ops of the decode can use them later.
     */
    void finish() {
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
