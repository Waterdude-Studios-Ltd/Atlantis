package de.waterdu.atlantis.util.java;

import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link ReflectionUtils}.
 */
class ReflectionUtilsTest {

    /**
     * Holds fields and methods for the reflection tests to look up.
     */
    @SuppressWarnings("unused")
    private static final class Fields {
        String plain;
        Map<String, List<Integer>> parameterized;
        List<String>[] genericArray;
        int primitive;

        /**
         * Creates a greeting for a name.
         *
         * @param name the name to greet
         * @return {@code "hi "} followed by the name
         */
        public String greet(String name) {
            return "hi " + name;
        }

        /**
         * Always throws an {@link IllegalStateException}.
         *
         * @throws IllegalStateException always
         */
        public void fail() {
            throw new IllegalStateException("expected");
        }
    }

    /**
     * Fails to initialize, so that a test can tell if a lookup initializes it.
     */
    @SuppressWarnings("unused")
    private static final class FailsToInitialize {

        static {
            if (Boolean.TRUE) {
                throw new IllegalStateException("expected");
            }
        }

        /**
         * Prevents instantiation.
         */
        private FailsToInitialize() {}
    }

    /**
     * Checks that {@link ReflectionUtils#getTypeForField} returns the full generic type of plain, primitive,
     * parameterized and generic array fields.
     */
    @Test
    void typeForField() throws NoSuchFieldException {
        assertThat(ReflectionUtils.getTypeForField(Fields.class.getDeclaredField("plain"))).isEqualTo(String.class);
        assertThat(ReflectionUtils.getTypeForField(Fields.class.getDeclaredField("primitive"))).isEqualTo(int.class);
        assertThat(ReflectionUtils.getTypeForField(Fields.class.getDeclaredField("parameterized")))
                .isEqualTo(new TypeToken<Map<String, List<Integer>>>() {}.getType());
        assertThat(ReflectionUtils.getTypeForField(Fields.class.getDeclaredField("genericArray")))
                .isEqualTo(new TypeToken<List<String>[]>() {}.getType());
    }

    /**
     * Checks that {@link ReflectionUtils#doesClassExist} finds present classes and not absent ones.
     */
    @Test
    void doesClassExist() {
        assertThat(ReflectionUtils.doesClassExist("java.lang.String")).isTrue();
        assertThat(ReflectionUtils.doesClassExist("de.waterdu.atlantis.DoesNotExist")).isFalse();
    }

    /**
     * Checks that {@link ReflectionUtils#invokeSafely} returns the result of the method, or {@code null} if the
     * method throws.
     */
    @Test
    void invokeSafely() throws NoSuchMethodException {
        var fields = new Fields();

        String greeting = ReflectionUtils.invokeSafely(Fields.class.getMethod("greet", String.class), fields, "water");
        Object failed = ReflectionUtils.invokeSafely(Fields.class.getMethod("fail"), fields);

        assertThat(greeting).isEqualTo("hi water");
        assertThat(failed).isNull();
    }

    /**
     * Checks that {@link ReflectionUtils#doesClassExist} does not initialize the class, so a class with a failing
     * initializer still exists.
     */
    @Test
    void doesClassExistDoesNotInitializeTheClass() {
        assertThat(ReflectionUtils.doesClassExist(FailsToInitialize.class.getName())).isTrue();
    }

    /**
     * Checks that {@link ReflectionUtils#invokeSafely} returns {@code null} for arguments that do not match the
     * method, and for a static call on an instance method.
     */
    @Test
    void invokeSafelyReturnsNullForBadArguments() throws NoSuchMethodException {
        var greet = Fields.class.getMethod("greet", String.class);

        Object wrongType = ReflectionUtils.invokeSafely(greet, new Fields(), 5);
        Object noTarget = ReflectionUtils.invokeSafely(greet, null, "water");

        assertThat(wrongType).isNull();
        assertThat(noTarget).isNull();
    }

    /**
     * Checks that {@link ReflectionUtils#declaredField} finds a declared field, and throws an unchecked exception
     * for a missing one.
     */
    @Test
    void declaredFieldFindsTheFieldOrThrowsUnchecked() {
        assertThat(ReflectionUtils.declaredField(Fields.class, "plain").getName()).isEqualTo("plain");
        assertThatThrownBy(() -> ReflectionUtils.declaredField(Fields.class, "missing")).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that {@link ReflectionUtils#write} and {@link ReflectionUtils#read} write and read a field.
     */
    @Test
    void writeAndReadAField() {
        var fields = new Fields();
        var field = ReflectionUtils.declaredField(Fields.class, "plain");

        ReflectionUtils.write(field, fields, "value");

        assertThat(ReflectionUtils.read(field, fields)).isEqualTo("value");
    }
}
