package de.waterdu.atlantis.trident.reload;

import de.waterdu.atlantis.trident.TridentMessage;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.RecordComponentNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Holds the differences between two generations of the classes of an addon. Normal classes are compared by hash, and
 * each changed class is classified with ASM as a body-only change, which a stock JVM can redefine, or a schema
 * change, which needs enhanced redefinition. Mixin classes are reported separately, because Mixin applies them to
 * their targets and the JVM never loads them as normal classes.
 *
 * @param added the binary names of the normal classes that only the new generation has
 * @param removed the binary names of the normal classes that only the old generation has
 * @param changed the changed normal classes, by binary name
 * @param mixins the added, removed and changed mixin classes, by binary name
 */
public record AddonDiff(Set<String> added, Set<String> removed, Map<String, ClassChange> changed,
                       Map<String, MixinChange> mixins) {

    /**
     * The descriptor of the {@code @Mixin} annotation.
     */
    public static final String MIXIN_DESCRIPTOR = "Lorg/spongepowered/asm/mixin/Mixin;";

    private static final int DEFAULT_MIXIN_PRIORITY = 1000;
    private static final int IGNORED_ACCESS = Opcodes.ACC_SUPER | Opcodes.ACC_DEPRECATED | Opcodes.ACC_SYNTHETIC;
    private static final int IGNORED_MEMBER_ACCESS = Opcodes.ACC_DEPRECATED;

    /**
     * Makes an immutable diff.
     *
     * @param added the binary names of the normal classes that only the new generation has
     * @param removed the binary names of the normal classes that only the old generation has
     * @param changed the changed normal classes, by binary name
     * @param mixins the added, removed and changed mixin classes, by binary name
     */
    public AddonDiff {
        added = Collections.unmodifiableSortedSet(new TreeSet<>(added));
        removed = Collections.unmodifiableSortedSet(new TreeSet<>(removed));
        changed = Collections.unmodifiableSortedMap(new TreeMap<>(changed));
        mixins = Collections.unmodifiableSortedMap(new TreeMap<>(mixins));
    }

    /**
     * Compares two generations of the classes of an addon.
     *
     * @param oldClasses the bytes of each class of the old generation, by binary name
     * @param newClasses the bytes of each class of the new generation, by binary name
     * @return the differences
     */
    public static AddonDiff compute(Map<String, byte[]> oldClasses, Map<String, byte[]> newClasses) {
        var added = new TreeSet<String>();
        var removed = new TreeSet<String>();
        var changed = new TreeMap<String, ClassChange>();
        var mixins = new TreeMap<String, MixinChange>();

        for (var entry : newClasses.entrySet()) {
            var name = entry.getKey();
            var oldBytes = oldClasses.get(name);
            var newNode = AddonDiff.read(entry.getValue());
            if (oldBytes == null) {
                if (AddonDiff.isMixin(newNode)) {
                    mixins.put(name, new MixinChange(name, MixinChange.Kind.ADDED, List.of("added mixin " + name),
                            AddonDiff.mixinTargets(newNode)));
                } else {
                    added.add(name);
                }

                continue;
            }

            if (Arrays.equals(oldBytes, entry.getValue())) {
                continue;
            }

            var oldNode = AddonDiff.read(oldBytes);
            if (AddonDiff.isMixin(oldNode) || AddonDiff.isMixin(newNode)) {
                mixins.put(name, AddonDiff.classifyMixin(name, oldNode, newNode));
            } else {
                var differences = AddonDiff.schemaDifferences(oldNode, newNode);
                var kind = differences.isEmpty() ? ClassChange.Kind.BODY_ONLY : ClassChange.Kind.SCHEMA;
                changed.put(name, new ClassChange(name, kind, differences));
            }
        }

        for (var entry : oldClasses.entrySet()) {
            var name = entry.getKey();
            if (newClasses.containsKey(name)) {
                continue;
            }

            var oldNode = AddonDiff.read(entry.getValue());
            if (AddonDiff.isMixin(oldNode)) {
                mixins.put(name, new MixinChange(name, MixinChange.Kind.REMOVED, List.of("removed mixin " + name),
                        AddonDiff.mixinTargets(oldNode)));
            } else {
                removed.add(name);
            }
        }

        return new AddonDiff(added, removed, changed, mixins);
    }

    /**
     * Computes the SHA-256 hash of the bytes.
     *
     * @param bytes the bytes, such as the bytes of a class file
     * @return the hash as lowercase hexadecimal text
     */
    public static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("The JVM has no SHA-256", e);
        }
    }

    /**
     * Tells if the class file is a mixin class, which has a visible or invisible {@code @Mixin} annotation.
     *
     * @param bytes the bytes of the class file
     * @return {@code true} if the class is a mixin class
     */
    public static boolean isMixin(byte[] bytes) {
        return AddonDiff.isMixin(AddonDiff.read(bytes));
    }

    /**
     * @return {@code true} if nothing changed
     */
    public boolean isEmpty() {
        return this.added.isEmpty() && this.removed.isEmpty() && this.changed.isEmpty() && this.mixins.isEmpty();
    }

    /**
     * Leaves mixin classes out.
     *
     * @param names the binary names of the mixin classes to leave out
     * @return the diff without them
     */
    AddonDiff withoutMixins(Set<String> names) {
        if (names.isEmpty()) {
            return this;
        }

        var kept = new TreeMap<>(this.mixins);
        kept.keySet().removeAll(names);
        return new AddonDiff(this.added, this.removed, this.changed, kept);
    }

    /**
     * Decides which changes the JVM allows. Changes to classes that are not loaded need no redefinition, because the
     * class source gives the new bytes when the class loads.
     *
     * @param diff the differences
     * @param capabilities what the JVM and the agent allow Trident to change
     * @param isLoaded tells if the class with the binary name is loaded
     * @return the plan, which lists the allowed and the refused changes
     */
    public static Plan plan(AddonDiff diff, TridentInstrumentation.Capabilities capabilities, Predicate<String> isLoaded) {
        var redefine = new TreeSet<String>();
        var deferred = new TreeSet<String>();
        var mixins = new TreeSet<String>();
        var stale = new TreeSet<String>();
        var refused = new ArrayList<Refusal>();

        for (var change : diff.changed().values()) {
            if (!isLoaded.test(change.name())) {
                deferred.add(change.name());
            } else if (!capabilities.canRedefine()) {
                refused.add(new Refusal(change.name(), AddonDiff.noRedefinitionReason(capabilities)));
            } else if (change.kind() == ClassChange.Kind.SCHEMA && !capabilities.enhancedRedefinition()) {
                refused.add(new Refusal(change.name(), TridentMessage.of("schema change needs the JetBrains Runtime with "
                        + "-XX:+AllowEnhancedClassRedefinition: {}", TridentMessage.join(", ", change.differences()))));
            } else {
                redefine.add(change.name());
            }
        }

        for (var name : diff.removed()) {
            if (isLoaded.test(name)) {
                stale.add(name);
            }
        }

        for (var change : diff.mixins().values()) {
            var loadedTargets = change.targets().stream().anyMatch(isLoaded);
            if (change.kind() == MixinChange.Kind.BODY_ONLY) {
                if (!loadedTargets || capabilities.canRedefine()) {
                    mixins.add(change.name());
                } else {
                    refused.add(new Refusal(change.name(), AddonDiff.noRedefinitionReason(capabilities)));
                }
            } else if (capabilities.canChangeSchema()) {
                mixins.add(change.name());
            } else {
                refused.add(new Refusal(change.name(), TridentMessage.of("mixin structure change needs the JetBrains Runtime with "
                        + "-XX:+AllowEnhancedClassRedefinition: {}", TridentMessage.join(", ", change.differences()))));
            }
        }

        return new Plan(redefine, deferred, mixins, stale, refused);
    }

    /**
     * @param capabilities what the JVM and the agent allow Trident to change
     * @return the reason why Trident cannot redefine classes
     */
    private static TridentMessage noRedefinitionReason(TridentInstrumentation.Capabilities capabilities) {
        return TridentMessage.text(capabilities.agent()
                ? "the JVM cannot redefine classes"
                : "the class is loaded and the Atlantis agent is not loaded (launch with -javaagent)");
    }

    /**
     * Reads the class file without code.
     *
     * @param bytes the bytes of the class file
     * @return the class node
     */
    private static ClassNode read(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    /**
     * @param node the class node
     * @return the {@code @Mixin} annotation of the class, or {@code null} if the class is not a mixin class
     */
    private static @Nullable AnnotationNode mixinAnnotation(ClassNode node) {
        for (var annotations : List.of(
                Objects.requireNonNullElse(node.invisibleAnnotations, List.<AnnotationNode>of()),
                Objects.requireNonNullElse(node.visibleAnnotations, List.<AnnotationNode>of()))) {
            for (var annotation : annotations) {
                if (MIXIN_DESCRIPTOR.equals(annotation.desc)) {
                    return annotation;
                }
            }
        }
        return null;
    }

    /**
     * @param node the class node
     * @return {@code true} if the class is a mixin class
     */
    private static boolean isMixin(ClassNode node) {
        return AddonDiff.mixinAnnotation(node) != null;
    }

    /**
     * Gets the targets of a mixin class from the {@code value} and {@code targets} of its {@code @Mixin} annotation.
     *
     * @param node the class node
     * @return the binary names of the targets, sorted
     */
    @ApiStatus.Internal
    public static List<String> mixinTargets(ClassNode node) {
        var targets = new TreeSet<String>();
        var annotation = AddonDiff.mixinAnnotation(node);
        if (annotation == null || annotation.values == null) {
            return List.of();
        }

        for (var i = 0; i + 1 < annotation.values.size(); i += 2) {
            var key = annotation.values.get(i);
            var value = annotation.values.get(i + 1);
            if ("value".equals(key) && value instanceof List<?> list) {
                for (var element : list) {
                    if (element instanceof Type type) {
                        targets.add(type.getClassName());
                    }
                }
            } else if ("targets".equals(key) && value instanceof List<?> list) {
                for (var element : list) {
                    targets.add(element.toString().replace('/', '.'));
                }
            }
        }

        return List.copyOf(targets);
    }

    /**
     * @param node the class node
     * @return the {@code priority} of the {@code @Mixin} annotation of the class
     */
    private static int mixinPriority(ClassNode node) {
        var annotation = AddonDiff.mixinAnnotation(node);
        if (annotation != null && annotation.values != null) {
            for (var i = 0; i + 1 < annotation.values.size(); i += 2) {
                if ("priority".equals(annotation.values.get(i)) && annotation.values.get(i + 1) instanceof Integer p) {
                    return p;
                }
            }
        }
        return DEFAULT_MIXIN_PRIORITY;
    }

    /**
     * Classifies a changed mixin class.
     *
     * @param name the binary name of the class
     * @param oldNode the old class
     * @param newNode the new class
     * @return the change
     */
    private static MixinChange classifyMixin(String name, ClassNode oldNode, ClassNode newNode) {
        var differences = new ArrayList<String>();
        if (!AddonDiff.isMixin(newNode)) {
            differences.add("class is no longer a mixin");
        } else if (!AddonDiff.isMixin(oldNode)) {
            differences.add("class is now a mixin");
        }

        var oldTargets = AddonDiff.mixinTargets(oldNode);
        var newTargets = AddonDiff.mixinTargets(newNode);
        if (!oldTargets.equals(newTargets)) {
            differences.add("changed mixin targets: " + oldTargets + " -> " + newTargets);
        }

        var oldPriority = AddonDiff.mixinPriority(oldNode);
        var newPriority = AddonDiff.mixinPriority(newNode);
        if (oldPriority != newPriority) {
            differences.add("changed mixin priority: " + oldPriority + " -> " + newPriority);
        }

        differences.addAll(AddonDiff.schemaDifferences(oldNode, newNode));
        var kind = differences.isEmpty() ? MixinChange.Kind.BODY_ONLY : MixinChange.Kind.STRUCTURAL;
        var targets = new TreeSet<>(oldTargets);
        targets.addAll(newTargets);

        return new MixinChange(name, kind, differences, List.copyOf(targets));
    }

    /**
     * Lists the differences that a stock JVM refuses on redefinition: superclass, interfaces and their order, class
     * modifiers, nest attributes, permitted subclasses, record components with their generic signatures, the fields
     * with their modifiers and order, and the methods with their modifiers.
     *
     * @param oldNode the old class
     * @param newNode the new class
     * @return the human-readable differences, empty if only method bodies changed
     */
    static List<String> schemaDifferences(ClassNode oldNode, ClassNode newNode) {
        var differences = new ArrayList<String>();
        if (!Objects.equals(oldNode.superName, newNode.superName)) {
            differences.add("changed superclass: " + oldNode.superName + " -> " + newNode.superName);
        }

        var oldInterfaces = new TreeSet<>(Objects.requireNonNullElse(oldNode.interfaces, List.of()));
        var newInterfaces = new TreeSet<>(Objects.requireNonNullElse(newNode.interfaces, List.of()));
        for (var name : newInterfaces) {
            if (!oldInterfaces.contains(name)) {
                differences.add("added interface " + name);
            }
        }

        for (var name : oldInterfaces) {
            if (!newInterfaces.contains(name)) {
                differences.add("removed interface " + name);
            }
        }

        var oldInterfaceOrder = Objects.requireNonNullElse(oldNode.interfaces, List.<String>of());
        var newInterfaceOrder = Objects.requireNonNullElse(newNode.interfaces, List.<String>of());
        if (oldInterfaces.equals(newInterfaces) && !oldInterfaceOrder.equals(newInterfaceOrder)) {
            differences.add("reordered interfaces: " + oldInterfaceOrder + " -> " + newInterfaceOrder);
        }

        var oldAccess = oldNode.access & ~IGNORED_ACCESS;
        var newAccess = newNode.access & ~IGNORED_ACCESS;
        if (oldAccess != newAccess) {
            differences.add("changed class modifiers: " + AddonDiff.access(oldAccess) + " -> " + AddonDiff.access(newAccess));
        }

        if (!Objects.equals(oldNode.nestHostClass, newNode.nestHostClass)) {
            differences.add("changed nest host: " + oldNode.nestHostClass + " -> " + newNode.nestHostClass);
        }

        if (!Objects.equals(AddonDiff.sorted(oldNode.nestMembers), AddonDiff.sorted(newNode.nestMembers))) {
            differences.add("changed nest members: " + AddonDiff.sorted(oldNode.nestMembers) + " -> "
                    + AddonDiff.sorted(newNode.nestMembers));
        }

        if (!Objects.equals(AddonDiff.sorted(oldNode.permittedSubclasses), AddonDiff.sorted(newNode.permittedSubclasses))) {
            differences.add("changed permitted subclasses: " + AddonDiff.sorted(oldNode.permittedSubclasses) + " -> "
                    + AddonDiff.sorted(newNode.permittedSubclasses));
        }

        if (!AddonDiff.recordComponents(oldNode).equals(AddonDiff.recordComponents(newNode))) {
            differences.add("changed record components: " + AddonDiff.recordComponents(oldNode) + " -> "
                    + AddonDiff.recordComponents(newNode));
        }

        var oldFields = AddonDiff.fields(oldNode);
        var newFields = AddonDiff.fields(newNode);
        for (var entry : newFields.entrySet()) {
            var old = oldFields.get(entry.getKey());
            var field = entry.getValue();
            if (old == null) {
                differences.add("added field " + field.name + " " + field.desc);
            } else if (!old.desc.equals(field.desc)) {
                differences.add("changed type of field " + field.name + ": " + old.desc + " -> " + field.desc);
            } else if ((old.access & ~IGNORED_MEMBER_ACCESS) != (field.access & ~IGNORED_MEMBER_ACCESS)) {
                differences.add("changed modifiers of field " + field.name + ": "
                        + AddonDiff.access(old.access & ~IGNORED_MEMBER_ACCESS) + " -> "
                        + AddonDiff.access(field.access & ~IGNORED_MEMBER_ACCESS));
            }
        }

        for (var entry : oldFields.entrySet()) {
            if (!newFields.containsKey(entry.getKey())) {
                differences.add("removed field " + entry.getValue().name + " " + entry.getValue().desc);
            }
        }

        var oldFieldOrder = oldFields.keySet().stream().filter(newFields::containsKey).toList();
        var newFieldOrder = newFields.keySet().stream().filter(oldFields::containsKey).toList();
        if (!oldFieldOrder.equals(newFieldOrder)) {
            differences.add("reordered fields: " + oldFieldOrder + " -> " + newFieldOrder);
        }

        var oldMethods = AddonDiff.methods(oldNode);
        var newMethods = AddonDiff.methods(newNode);
        for (var entry : newMethods.entrySet()) {
            var old = oldMethods.get(entry.getKey());
            var method = entry.getValue();
            if (old == null) {
                differences.add("added method " + entry.getKey());
            } else if ((old.access & ~IGNORED_MEMBER_ACCESS) != (method.access & ~IGNORED_MEMBER_ACCESS)) {
                differences.add("changed modifiers of method " + entry.getKey() + ": "
                        + AddonDiff.access(old.access & ~IGNORED_MEMBER_ACCESS) + " -> "
                        + AddonDiff.access(method.access & ~IGNORED_MEMBER_ACCESS));
            }
        }

        for (var name : oldMethods.keySet()) {
            if (!newMethods.containsKey(name)) {
                differences.add("removed method " + name);
            }
        }

        return differences;
    }

    /**
     * @param node the class node
     * @return the fields of the class, by name
     */
    private static Map<String, FieldNode> fields(ClassNode node) {
        var fields = new LinkedHashMap<String, FieldNode>();
        for (var field : node.fields) {
            fields.put(field.name, field);
        }
        return fields;
    }

    /**
     * @param node the class node
     * @return the methods of the class, by name and descriptor
     */
    private static Map<String, MethodNode> methods(ClassNode node) {
        var methods = new LinkedHashMap<String, MethodNode>();
        for (var method : node.methods) {
            methods.put(method.name + method.desc, method);
        }
        return methods;
    }

    /**
     * @param node the class node
     * @return the record components of the class as name, descriptor and generic signature, in declaration order
     */
    private static List<String> recordComponents(ClassNode node) {
        if (node.recordComponents == null) {
            return List.of();
        }
        return node.recordComponents.stream().map(AddonDiff::recordComponent).toList();
    }

    /**
     * @param component the record component
     * @return the name, descriptor and generic signature of the component
     */
    private static String recordComponent(RecordComponentNode component) {
        return component.name + " " + component.descriptor + (component.signature == null ? "" : " " + component.signature);
    }

    /**
     * @param names the names, or {@code null}
     * @return the names in a sorted set
     */
    private static Set<String> sorted(@Nullable List<String> names) {
        return names == null ? Set.of() : new TreeSet<>(names);
    }

    /**
     * Formats access flags as modifier keywords.
     *
     * @param access the access flags
     * @return the modifier keywords, or {@code package-private} if there are none
     */
    private static String access(int access) {
        var parts = new ArrayList<String>();
        var flags = new Object[][] {
                {Opcodes.ACC_PUBLIC, "public"}, {Opcodes.ACC_PRIVATE, "private"}, {Opcodes.ACC_PROTECTED, "protected"},
                {Opcodes.ACC_STATIC, "static"}, {Opcodes.ACC_FINAL, "final"}, {Opcodes.ACC_SYNCHRONIZED, "synchronized"},
                {Opcodes.ACC_VOLATILE, "volatile"}, {Opcodes.ACC_TRANSIENT, "transient"},
                {Opcodes.ACC_NATIVE, "native"}, {Opcodes.ACC_INTERFACE, "interface"},
                {Opcodes.ACC_ABSTRACT, "abstract"}, {Opcodes.ACC_STRICT, "strictfp"},
                {Opcodes.ACC_SYNTHETIC, "synthetic"}, {Opcodes.ACC_ANNOTATION, "annotation"},
                {Opcodes.ACC_ENUM, "enum"}, {Opcodes.ACC_RECORD, "record"}};
        var remaining = access;
        for (var flag : flags) {
            var bit = (int) flag[0];
            if ((remaining & bit) != 0) {
                parts.add((String) flag[1]);
                remaining &= ~bit;
            }
        }

        if (remaining != 0) {
            parts.add("0x" + Integer.toHexString(remaining));
        }

        return parts.isEmpty() ? "package-private" : String.join(" ", parts);
    }

    /**
     * Holds a change to a normal class.
     *
     * @param name the binary name of the class
     * @param kind the kind of change
     * @param differences the human-readable schema differences, empty for a body-only change
     */
    public record ClassChange(String name, Kind kind, List<String> differences) {

        /**
         * Makes an immutable change.
         *
         * @param name the binary name of the class
         * @param kind the kind of change
         * @param differences the human-readable schema differences, empty for a body-only change
         */
        public ClassChange {
            differences = List.copyOf(differences);
        }

        /**
         * Tells how much of a class changed.
         */
        public enum Kind {
            /**
             * Only method bodies changed, which a stock JVM can redefine.
             */
            BODY_ONLY,
            /**
             * The superclass, interfaces, modifiers, fields or methods changed, which needs enhanced redefinition.
             */
            SCHEMA
        }
    }

    /**
     * Holds a change to a mixin class.
     *
     * @param name the binary name of the mixin class
     * @param kind the kind of change
     * @param differences the human-readable differences, empty for a body-only change
     * @param targets the binary names of the targets of the old and the new mixin class
     */
    public record MixinChange(String name, Kind kind, List<String> differences, List<String> targets) {

        /**
         * Makes an immutable change.
         *
         * @param name the binary name of the mixin class
         * @param kind the kind of change
         * @param differences the human-readable differences, empty for a body-only change
         * @param targets the binary names of the targets of the old and the new mixin class
         */
        public MixinChange {
            differences = List.copyOf(differences);
            targets = List.copyOf(targets);
        }

        /**
         * Tells how a mixin class changed.
         */
        public enum Kind {
            /**
             * The mixin class is new.
             */
            ADDED,
            /**
             * The mixin class was removed.
             */
            REMOVED,
            /**
             * Only method bodies or injection points changed, so the targets keep their fields and methods.
             */
            BODY_ONLY,
            /**
             * Methods, fields, interfaces, targets or the priority changed, which changes the schema of the targets.
             */
            STRUCTURAL
        }
    }

    /**
     * Holds a change that the JVM does not allow.
     *
     * @param name the binary name of the class
     * @param details why the change is refused, with the differences marked as data
     */
    public record Refusal(String name, TridentMessage details) {

        /**
         * Creates a refusal with a reason that has no data.
         *
         * @param name the binary name of the class
         * @param reason why the change is refused
         */
        public Refusal(String name, String reason) {
            this(name, TridentMessage.text(reason));
        }

        /**
         * @return why the change is refused, as one text
         */
        public String reason() {
            return this.details.plain();
        }
    }

    /**
     * Holds the changes that Trident can apply and the changes that it refuses.
     *
     * @param redefine the binary names of the changed, loaded classes to redefine
     * @param deferred the binary names of the changed classes that are not loaded, which only need the new class
     *     source
     * @param mixins the binary names of the mixin classes to apply again
     * @param stale the binary names of the removed classes that stay loaded but unused
     * @param refused the changes that the JVM does not allow
     */
    public record Plan(Set<String> redefine, Set<String> deferred, Set<String> mixins, Set<String> stale,
                       List<Refusal> refused) {

        /**
         * Makes an immutable plan.
         *
         * @param redefine the binary names of the changed, loaded classes to redefine
         * @param deferred the binary names of the changed classes that are not loaded
         * @param mixins the binary names of the mixin classes to apply again
         * @param stale the binary names of the removed classes that stay loaded but unused
         * @param refused the changes that the JVM does not allow
         */
        public Plan {
            redefine = Collections.unmodifiableSortedSet(new TreeSet<>(redefine));
            deferred = Collections.unmodifiableSortedSet(new TreeSet<>(deferred));
            mixins = Collections.unmodifiableSortedSet(new TreeSet<>(mixins));
            stale = Collections.unmodifiableSortedSet(new TreeSet<>(stale));
            refused = List.copyOf(refused);
        }

        /**
         * @return {@code true} if the JVM allows every change
         */
        public boolean allowed() {
            return this.refused.isEmpty();
        }
    }
}
