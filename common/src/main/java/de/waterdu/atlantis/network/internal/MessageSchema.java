package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.NullMarked;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;

/**
 * Gives the IDs of Tine messages and the schema text and hash of their types. A server and a client compare the hashes
 * to find the Tines whose messages both sides encode the same way.
 */
@NullMarked
public final class MessageSchema {

    /**
     * Prevents instantiation.
     */
    private MessageSchema() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives the ID of a message: {@code <tine id>:<record name in snake case>}, or {@code <tine id>:<name>} if the
     * type has {@link MessageId}.
     *
     * @param tineId the ID of the Tine that owns the message
     * @param type the message type
     * @return the message ID
     * @throws IllegalArgumentException if the Tine ID is not a valid namespace, or the name is not a valid path
     */
    public static String id(String tineId, Class<? extends TineMessage> type) {
        if (!ResourceLocation.isValidNamespace(tineId)) {
            throw new IllegalArgumentException("The Tine ID \"" + tineId + "\" of message " + type.getName()
                + " is not a valid namespace.");
        }

        var annotation = type.getAnnotation(MessageId.class);
        var name = annotation == null ? snakeCase(type.getSimpleName()) : annotation.value();
        if (!ResourceLocation.isValidPath(name)) {
            throw new IllegalArgumentException("The name \"" + name + "\" of message " + type.getName()
                + " is not a valid resource location path. Give the message a name with @MessageId.");
        }

        return tineId + ":" + name;
    }

    /**
     * Gives the canonical text of a supported type. A record of a Tine gives its simple name and each component by
     * name and type, with nested records expanded, and an enum of a Tine gives its simple name and its constants. A
     * type that no Tine owns, such as a type of Minecraft, gives its structure only, because its names depend on the
     * mappings of the game: an enum gives its constants, which keep their names, and a record gives the types of its
     * components. A record that is already being expanded gives only its simple name, or {@code ^n} if no Tine owns
     * it, where {@code n} counts the records up to it on the path. Boxes give the name of their primitive, because
     * they encode the same way.
     *
     * @param type the type to describe
     * @return the canonical text
     * @throws IllegalArgumentException if the type is not supported
     */
    public static String describe(Type type) {
        RecordCodec.requireSupported(type);

        var builder = new StringBuilder();
        describe(type, new ArrayDeque<>(), builder);
        return builder.toString();
    }

    /**
     * Hashes the descriptions of a schema. The hash does not depend on their order.
     *
     * @param descriptions the descriptions, such as from {@link #describe(Type)}
     * @return the first eight bytes, big-endian, of the SHA-256 digest of the sorted descriptions joined with
     *     {@code \n}
     */
    public static long hash(Collection<String> descriptions) {
        var sorted = new ArrayList<>(descriptions);
        sorted.sort(null);

        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", sorted).getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("The JVM has no SHA-256.", e);
        }
    }

    /**
     * Appends the canonical text of a supported type.
     *
     * @param type the type, which {@link RecordCodec#requireSupported(Type)} accepted
     * @param path the records that are being expanded
     * @param builder the builder to append to
     */
    private static void describe(Type type, Deque<Class<?>> path, StringBuilder builder) {
        if (type instanceof ParameterizedType parameterized) {
            builder.append(((Class<?>) parameterized.getRawType()).getSimpleName()).append('<');
            var arguments = parameterized.getActualTypeArguments();
            for (var i = 0; i < arguments.length; i++) {
                if (i > 0) {
                    builder.append(", ");
                }

                describe(arguments[i], path, builder);
            }

            builder.append('>');
            return;
        }

        var clazz = (Class<?>) type;
        var leaf = RecordCodec.leafName(clazz);
        if (leaf != null) {
            builder.append(leaf);
            return;
        }

        var named = TineOwnership.ownerOf(clazz) != null;
        if (clazz.isEnum()) {
            var names = new ArrayList<String>();
            for (var constant : clazz.getEnumConstants()) {
                names.add(((Enum<?>) constant).name());
            }

            builder.append(named ? clazz.getSimpleName() : "").append('{').append(String.join(", ", names)).append('}');
            return;
        }

        var level = levelOf(path, clazz);
        if (level > 0) {
            builder.append(named ? clazz.getSimpleName() : "^" + level);
            return;
        }

        if (named) {
            builder.append(clazz.getSimpleName());
        }

        path.push(clazz);
        builder.append('(');
        var components = clazz.getRecordComponents();
        for (var i = 0; i < components.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }

            if (named) {
                builder.append(components[i].getName()).append(": ");
            }

            describe(components[i].getGenericType(), path, builder);
        }

        builder.append(')');
        path.pop();
    }

    /**
     * @param path the records that are being expanded, the innermost first
     * @param clazz a record class
     * @return the position of the record on the path, from {@code 1} for the innermost, or {@code 0} if it is not on
     *     the path
     */
    private static int levelOf(Deque<Class<?>> path, Class<?> clazz) {
        var level = 1;
        for (var expanded : path) {
            if (expanded == clazz) {
                return level;
            }

            level++;
        }

        return 0;
    }

    /**
     * Converts a class name such as {@code PointsChanged} or {@code HTTPServerReady} to snake case, such as
     * {@code points_changed} or {@code http_server_ready}.
     *
     * @param name the class name
     * @return the name in snake case
     */
    static String snakeCase(String name) {
        var builder = new StringBuilder(name.length() + 4);
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (Character.isUpperCase(c) && i > 0 && startsWord(name, i)) {
                builder.append('_');
            }

            builder.append(Character.toLowerCase(c));
        }

        return builder.toString();
    }

    /**
     * @param name the class name
     * @param index the index of an uppercase character after the first character
     * @return whether the character starts a new word
     */
    private static boolean startsWord(String name, int index) {
        var previous = name.charAt(index - 1);
        if (!Character.isUpperCase(previous)) {
            return true;
        }
        return index + 1 < name.length() && Character.isLowerCase(name.charAt(index + 1));
    }
}
