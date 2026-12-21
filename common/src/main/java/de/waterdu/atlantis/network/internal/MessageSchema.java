package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.trident.AddonContainer;
import de.waterdu.atlantis.trident.Trident;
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
import java.util.Set;

/**
 * Gives the IDs of addon messages and the schema text and hash of their types. A server and a client compare the hashes
 * to find the addons whose messages both sides encode the same way.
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
     * Gives the ID of a message: {@code <addon id>:<record name in snake case>}, or {@code <addon id>:<name>} if the
     * type has {@link MessageId}.
     *
     * @param addonId the ID of the addon that owns the message
     * @param type the message type
     * @return the message ID
     * @throws IllegalArgumentException if the addon ID is not a valid namespace, or the name is not a valid path
     */
    public static String id(String addonId, Class<? extends AddonMessage> type) {
        if (!ResourceLocation.isValidNamespace(addonId)) {
            throw new IllegalArgumentException("The addon ID \"" + addonId + "\" of message " + type.getName()
                + " is not a valid namespace.");
        }

        var annotation = type.getAnnotation(MessageId.class);
        var name = annotation == null ? MessageNames.snakeCase(type.getSimpleName()) : annotation.value();
        if (!ResourceLocation.isValidPath(name)) {
            throw new IllegalArgumentException("The name \"" + name + "\" of message " + type.getName()
                + " is not a valid resource location path. Give the message a name with @MessageId.");
        }

        return addonId + ":" + name;
    }

    /**
     * Gives the canonical text of a supported type for the schema of a loaded addon, as
     * {@link #describe(Set, Type)} does with the class names that the scan of the addon found, without its client
     * classes ({@link AddonContainer#sharedClassNames()}), so that a client and a dedicated server give the same text.
     * Other addons do not change the text, also when they have classes with the same names.
     *
     * @param addonId the ID of the addon whose schema holds the type
     * @param type the type to describe
     * @return the canonical text
     * @throws IllegalArgumentException if the type is not supported, or no addon with the ID is loaded
     */
    public static String describe(String addonId, Type type) {
        var container = Trident.container(addonId);
        if (container == null) {
            throw new IllegalArgumentException("No addon with the ID \"" + addonId + "\" is loaded.");
        }
        return describe(container.sharedClassNames(), type);
    }

    /**
     * Gives the canonical text of a supported type. A record of the addon gives its simple name and each component by
     * name and type, with nested records expanded, and an enum of the addon gives its simple name and its constants.
     * A type that is not a class of the addon, such as a type of Minecraft, gives its structure only, because its names
     * can depend on the mappings of the game: an enum gives its constants, which keep their names, and a record gives
     * the types of its components. A record that is already being expanded gives only its simple name, or {@code ^n}
     * if it is not a class of the addon, where {@code n} counts the records up to it on the path. Boxes give the name
     * of their primitive, because they encode the same way.
     *
     * @param addonClasses the binary names of the classes of the addon whose schema holds the type. A nested class is a
     *     class of the addon if a class that encloses it is.
     * @param type the type to describe
     * @return the canonical text
     * @throws IllegalArgumentException if the type is not supported
     */
    public static String describe(Set<String> addonClasses, Type type) {
        RecordCodec.requireSupported(type);

        var builder = new StringBuilder();
        describe(type, addonClasses, new ArrayDeque<>(), builder);
        return builder.toString();
    }

    /**
     * Hashes the descriptions of a schema. The hash does not depend on their order.
     *
     * @param descriptions the descriptions, such as from {@link #describe(String, Type)}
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
     * @param addonClasses the binary names of the classes of the addon
     * @param path the records that are being expanded
     * @param builder the builder to append to
     */
    private static void describe(Type type, Set<String> addonClasses, Deque<Class<?>> path, StringBuilder builder) {
        if (type instanceof ParameterizedType parameterized) {
            builder.append(((Class<?>) parameterized.getRawType()).getSimpleName()).append('<');
            var arguments = parameterized.getActualTypeArguments();
            for (var i = 0; i < arguments.length; i++) {
                if (i > 0) {
                    builder.append(", ");
                }

                describe(arguments[i], addonClasses, path, builder);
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

        var named = isAddonClass(addonClasses, clazz);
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

            describe(components[i].getGenericType(), addonClasses, path, builder);
        }

        builder.append(')');
        path.pop();
    }

    /**
     * @param addonClasses the binary names of the classes of the addon
     * @param clazz a class
     * @return whether the class, or a class that encloses it, is a class of the addon
     */
    private static boolean isAddonClass(Set<String> addonClasses, Class<?> clazz) {
        for (Class<?> current = clazz; current != null; current = current.getEnclosingClass()) {
            if (addonClasses.contains(current.getName())) {
                return true;
            }
        }

        return false;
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
}
