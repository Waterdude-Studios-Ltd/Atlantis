package de.waterdu.atlantis.network.internal.decode;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Tests {@link DecodeWork} with a clock of its own.
 */
class DecodeWorkTest {

    private static final long MAX_NANOS = 50_000_000L;

    private long now = 5L;

    private int looks;

    private final DecodeWork work = new DecodeWork(this::look, 10_240, MAX_NANOS);

    /**
     * Checks that the count looks at the clock once for each {@value DecodeWork#STEPS_PER_CHECK} steps, that it ends the
     * decode after the longest time, and that it ends nothing after the decode.
     */
    @Test
    void theClockIsReadFromTimeToTime() {
        this.looks = 0;
        for (var i = 0; i < DecodeWork.STEPS_PER_CHECK * 3; i++) {
            this.work.step(1L);
        }

        assertThat(this.looks).isEqualTo(3);

        this.now += MAX_NANOS;
        this.work.step(DecodeWork.STEPS_PER_CHECK);
        this.now++;
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.work.step(DecodeWork.STEPS_PER_CHECK));
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.work.step(1L));

        this.work.finish();
        this.work.step(DecodeWork.STEPS_PER_CHECK);
    }

    /**
     * Checks that a list counts more steps in a larger message, and that a text counts its characters.
     */
    @Test
    void largeValuesLookMoreOften() {
        this.looks = 0;
        for (var i = 0; i < DecodeWork.STEPS_PER_CHECK / 10; i++) {
            this.work.stepList();
        }

        assertThat(this.looks).isEqualTo(1);

        this.work.stepText(DecodeWork.STEPS_PER_CHECK * 8);

        assertThat(this.looks).isEqualTo(2);
        assertThat(this.work.characters()).isEqualTo(DecodeWork.STEPS_PER_CHECK * 8L);
    }

    /**
     * Checks that the time holds what was charged, and that the decode ends when it charged too much.
     */
    @Test
    void chargesHaveALimit() {
        var most = DecodeKind.MESSAGE.maxLookups() * DecodeWork.PROFILE_NANOS;
        this.now += 10L;
        this.work.charge(most);

        assertThat(this.work.nanos()).isEqualTo(most + 10L);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.work.charge(1L)).withMessageContaining("invalid selectors");
        assertThat(this.work.nanos()).isEqualTo(most + 11L);
    }

    /**
     * Checks that only a string with a brace and many long numbers is refused, and as no bad frame.
     */
    @Test
    void aStringOfManyLongNumbersIsRefused() {
        this.work.stepParse("{" + "128b,".repeat(DecodeWork.MAX_LONG_NUMBERS));
        this.work.stepParse("{" + "12b,".repeat(DecodeWork.MAX_LONG_NUMBERS * 2));
        this.work.stepParse("1000 ".repeat(DecodeWork.MAX_LONG_NUMBERS * 2));

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.work.stepParse("{" + "1000,".repeat(DecodeWork.MAX_LONG_NUMBERS + 1)))
            .withMessageContaining("long numbers")
            .satisfies(problem -> assertThat(problem.advice()).contains("in parts").doesNotContain("raise"));
    }

    /**
     * Checks that a list is refused when the text of its errors could be too long, that a new value starts from zero,
     * and that a value without a text of its errors has no such limit.
     */
    @Test
    void aLongListIsRefused() {
        this.list(3_000);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.list(3_000)).withMessageContaining("too many elements");

        this.work.startValue();
        this.list(3_000);
        this.work.startValueWithoutErrorText();
        this.list(20_000);
        this.work.startValue();
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.list(20_000));
    }

    /**
     * Checks that the block tags of a message are refused above the limit of their blocks.
     */
    @Test
    void manyBlockTagsAreRefused() {
        this.work.tag((int) DecodeWork.MAX_TAG_BLOCKS);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.work.tag(1)).withMessageContaining("block tags");
    }

    /**
     * Counts the elements of a list.
     *
     * @param length the number of elements
     */
    private void list(int length) {
        for (var i = 0; i < length; i++) {
            this.work.element(i, this.work.characters());
        }
    }

    /**
     * @return the time of the test, and counts the look
     */
    private long look() {
        this.looks++;
        return this.now;
    }
}
