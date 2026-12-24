package de.waterdu.atlantis.trident.validation;

import de.waterdu.atlantis.trident.TridentMessage;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Finds the shared classes of an addon that name the client package of Atlantis, {@code de.waterdu.atlantis.client}. A
 * dedicated server never loads that package, so Trident refuses such an addon on each side and on each path: at
 * discovery and at a load, hotswap or reload. The addon plugin has the same rule in {@code generateClientClasses}, but
 * a compile reaches a watching server, and a jar from another build reaches any server, without that task.
 * The check reads only bytes, so it loads no class.
 */
@ApiStatus.Internal
public final class AddonClientApi {

    /**
     * The client package of Atlantis, with dots, because the isolation checks of Atlantis' own build refuse a constant
     * with the internal name in this class.
     */
    private static final String CLIENT_PACKAGE = "de.waterdu.atlantis.client";
    private static final String INTERNAL_PREFIX = CLIENT_PACKAGE.replace('.', '/') + "/";
    private static final Pattern CLIENT_TYPE = Pattern.compile(Pattern.quote(INTERNAL_PREFIX) + "[A-Za-z0-9_$/]+");
    private static final int UTF8_TAG = 1;
    private static final int SHOWN_CLASSES = 5;

    private AddonClientApi() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks each class that the source of the addon serves and that is not a client class of the addon. It reads the
     * {@link AddonSource#snapshot()}, whose bytes are in memory and are the bytes that load, and not the names of the
     * scan, because a compile can add a class to a dev addon after the scan. On Fabric, the bytes can be remapped to
     * intermediary, which does not change the names of Atlantis.
     * On a client, the {@value AddonSource#CLIENT_CLASSES} of a dev addon can be older than a new client class, so the
     * problem also tells how to update it there. At a runtime change, it adds that the game must restart, because
     * {@link AddonReloader} refuses the new client class also with an updated list.
     *
     * @param container the addon
     * @param dedicatedServer {@code true} on a dedicated server
     * @param runtimeChange {@code true} for a hotswap, reload or load, {@code false} for the discovery
     * @return the problem, which names the classes and the client types, without an end mark, or {@code null} if
     *     there is none
     */
    public static @Nullable TridentMessage problem(AddonContainer container, boolean dedicatedServer, boolean runtimeChange) {
        var source = container.source().snapshot();
        var uses = new ArrayList<TridentMessage>();
        for (var name : source.classNames()) {
            var bytes = container.clientClassNames().contains(name) ? null : source.classBytes(name);
            var types = bytes == null ? Set.<String>of() : AddonClientApi.clientTypes(bytes);
            if (!types.isEmpty()) {
                uses.add(TridentMessage.of("{} names {}", name, TridentMessage.join(", ", types)));
            }
        }

        if (uses.isEmpty()) {
            return null;
        }

        var shown = TridentMessage.join("; ", uses.subList(0, Math.min(uses.size(), SHOWN_CLASSES)));
        var others = uses.size() > SHOWN_CLASSES ? TridentMessage.of(" (and {} more)", uses.size() - SHOWN_CLASSES) : TridentMessage.text("");
        var problem = TridentMessage.of("{}{}, which a dedicated server never loads; move the code to {}", shown, others, "src/client");
        if (dedicatedServer || !container.source().isLive()) {
            return problem;
        }

        return TridentMessage.of("{}. If it is there already, run {} to update {}" + (runtimeChange ? ", then restart the game" : ""),
                problem, "./gradlew generateClientClasses", AddonSource.CLIENT_CLASSES);
    }

    /**
     * Finds the types of the client package of Atlantis that a class names. Each type that a class names, in a
     * descriptor, a signature, an annotation or an instruction, is in a UTF-8 entry of its constant pool. Most classes
     * do not have the name of the package in their bytes at all, so only the others are parsed.
     *
     * @param bytes the class file
     * @return the binary names of the types, sorted. A class that has the name of the package but that ASM cannot read
     *     gives the package.
     */
    static Set<String> clientTypes(byte[] bytes) {
        if (!new String(bytes, StandardCharsets.ISO_8859_1).contains(INTERNAL_PREFIX)) {
            return Set.of();
        }

        var types = new TreeSet<String>();
        try {
            var reader = new ClassReader(bytes);
            for (var index = 1; index < reader.getItemCount(); index++) {
                var offset = reader.getItem(index);
                if (offset <= 0 || bytes[offset - 1] != UTF8_TAG) {
                    continue;
                }

                var text = new String(bytes, offset + 2, reader.readUnsignedShort(offset), StandardCharsets.ISO_8859_1);
                CLIENT_TYPE.matcher(text).results().forEach(match -> types.add(match.group().replace('/', '.')));
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            types.add(CLIENT_PACKAGE);
        }

        return types;
    }
}
