package de.waterdu.atlantis.util.codec;

import com.google.gson.reflect.TypeToken;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link CompoundTagType} finds the tag type for a Java type and writes and reads its values.
 */
@MinecraftBootstrapped
class CompoundTagTypeTest {

    /**
     * Gets the arguments for {@link #scalarTypesRoundTrip}.
     *
     * @return a stream of a Java type, its expected tag type and a sample value
     */
    static Stream<Arguments> values() {
        return Stream.of(
                Arguments.of(int.class, CompoundTagType.INT_PRIMITIVE, 5),
                Arguments.of(long.class, CompoundTagType.LONG_PRIMITIVE, 5L),
                Arguments.of(boolean.class, CompoundTagType.BOOLEAN_PRIMITIVE, true),
                Arguments.of(byte.class, CompoundTagType.BYTE_PRIMITIVE, (byte) 5),
                Arguments.of(double.class, CompoundTagType.DOUBLE_PRIMITIVE, 5.5),
                Arguments.of(float.class, CompoundTagType.FLOAT_PRIMITIVE, 5.5f),
                Arguments.of(short.class, CompoundTagType.SHORT_PRIMITIVE, (short) 5),
                Arguments.of(Integer.class, CompoundTagType.INTEGER_OBJECT, 5),
                Arguments.of(Long.class, CompoundTagType.LONG_OBJECT, 5L),
                Arguments.of(Boolean.class, CompoundTagType.BOOLEAN_OBJECT, true),
                Arguments.of(Byte.class, CompoundTagType.BYTE_OBJECT, (byte) 5),
                Arguments.of(Double.class, CompoundTagType.DOUBLE_OBJECT, 5.5),
                Arguments.of(Float.class, CompoundTagType.FLOAT_OBJECT, 5.5f),
                Arguments.of(Short.class, CompoundTagType.SHORT_OBJECT, (short) 5),
                Arguments.of(String.class, CompoundTagType.STRING, "value"),
                Arguments.of(UUID.class, CompoundTagType.UUID, new UUID(1, 2))
        );
    }

    /**
     * Checks that a primitive, boxed, string or UUID type maps to the expected tag type, and that a written value
     * reads back as the same value.
     *
     * @param type the Java type
     * @param expected the expected tag type
     * @param value the value to write and read
     */
    @ParameterizedTest
    @MethodSource("values")
    void scalarTypesRoundTrip(Type type, CompoundTagType expected, Object value) {
        var tagType = Objects.requireNonNull(CompoundTagType.get(type));
        var tag = new CompoundTag();

        tagType.write(tag, "key", value);

        assertThat(tagType).isEqualTo(expected);
        assertThat((Object) tagType.read(tag, "key")).isEqualTo(value);
    }

    /**
     * Checks that {@code int}, {@code long} and {@code byte} arrays read back with the same elements.
     */
    @Test
    void arraysRoundTrip() {
        var tag = new CompoundTag();
        Objects.requireNonNull(CompoundTagType.get(int[].class)).write(tag, "ints", new int[]{1, 2});
        Objects.requireNonNull(CompoundTagType.get(long[].class)).write(tag, "longs", new long[]{3L});
        Objects.requireNonNull(CompoundTagType.get(byte[].class)).write(tag, "bytes", new byte[]{4});

        assertThat(CompoundTagType.INT_ARRAY.<int[]>read(tag, "ints")).containsExactly(1, 2);
        assertThat(CompoundTagType.LONG_ARRAY.<long[]>read(tag, "longs")).containsExactly(3L);
        assertThat(CompoundTagType.BYTE_ARRAY.<byte[]>read(tag, "bytes")).containsExactly((byte) 4);
    }

    /**
     * Checks that lists of {@link Integer}, {@link Long} and {@link Byte} are written as arrays and read back as
     * lists.
     */
    @Test
    void listsRoundTrip() {
        var tag = new CompoundTag();
        Objects.requireNonNull(CompoundTagType.get(TypeToken.getParameterized(List.class, Integer.class).getType())).write(tag, "ints", List.of(1, 2));
        Objects.requireNonNull(CompoundTagType.get(TypeToken.getParameterized(List.class, Long.class).getType())).write(tag, "longs", List.of(3L));
        Objects.requireNonNull(CompoundTagType.get(TypeToken.getParameterized(List.class, Byte.class).getType())).write(tag, "bytes", List.of((byte) 4));

        assertThat(tag.getIntArray("ints")).as("stored as an array").containsExactly(1, 2);
        assertThat(CompoundTagType.INTEGER_LIST.<List<Integer>>read(tag, "ints")).containsExactly(1, 2);
        assertThat(CompoundTagType.LONG_LIST.<List<Long>>read(tag, "longs")).containsExactly(3L);
        assertThat(CompoundTagType.BYTE_LIST.<List<Byte>>read(tag, "bytes")).containsExactly((byte) 4);
    }

    /**
     * Checks that an unsupported type and an unknown type name give no tag type.
     */
    @Test
    void unknownTypeIsEmpty() {
        assertThat(CompoundTagType.get(Object.class)).isNull();
        assertThat(CompoundTagType.get("not.a.Type")).isNull();
    }
}
