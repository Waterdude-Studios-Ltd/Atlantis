package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.trident.AddonSource;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds the synced values that the code of one generation of an addon declares, from the bytes of its classes, without
 * loading them. A declaration is a call of {@link Synced#perPlayer} or {@link Synced#global} whose name is a string
 * constant and whose type is a class literal, such as {@code Synced.perPlayer("example", "points", Integer.class, 0)}.
 * The ID of the addon and the default value can be any expression: the call checks the ID when it runs, and the default
 * value is not part of the schema.
 * <p>
 * The scan lets {@link AddonSchemas} put the synced values of an addon into its schema hash before the code of the
 * addon runs, also for a generation that is not loaded, such as the next generation of a reload. A declaration that the
 * scan cannot read, or two declarations of one name with another kind or type, make the scan fail.
 */
public final class SyncedScan {

    /**
     * The longest ID of a synced value, {@code <addon id>:<name>}, in characters.
     */
    public static final int MAX_ID_LENGTH = MessageRegistry.MAX_ID_LENGTH;

    private static final String OWNER = Type.getInternalName(Synced.class);
    private static final String DESCRIPTOR = Type.getMethodDescriptor(Type.getType(Synced.class), Type.getType(String.class), Type.getType(String.class),
            Type.getType(Class.class), Type.getType(Object.class));
    private static final String PER_PLAYER = "perPlayer";
    private static final String GLOBAL = "global";
    private static final byte[] MARKER = OWNER.getBytes(StandardCharsets.UTF_8);
    private static final Map<String, String> PRIMITIVE_BOXES = Map.of(
            "java/lang/Boolean", Boolean.class.getName(),
            "java/lang/Byte", Byte.class.getName(),
            "java/lang/Short", Short.class.getName(),
            "java/lang/Integer", Integer.class.getName(),
            "java/lang/Long", Long.class.getName(),
            "java/lang/Float", Float.class.getName(),
            "java/lang/Double", Double.class.getName()
    );

    /**
     * Prevents instantiation.
     */
    private SyncedScan() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Finds the synced values that classes declare.
     *
     * @param source the bytes of the generation
     * @param classNames the binary names of the classes of the generation
     * @return the declarations by name, sorted by name
     * @throws IllegalStateException if a declaration has a name that is not a string constant or not a valid path of
     *     a resource location, or a type that is not a class literal, if two declarations of one name differ, or if
     *     the bytes of a class cannot be read
     */
    public static Map<String, Declaration> scan(AddonSource source, Collection<String> classNames) {
        var declarations = new TreeMap<String, Located>();
        for (var className : new TreeSet<>(classNames)) {
            var bytes = source.classBytes(className);
            if (bytes == null || !SyncedScan.mentionsSynced(bytes)) {
                continue;
            }

            var node = new ClassNode();
            try {
                new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (RuntimeException e) {
                throw new IllegalStateException("the class " + className + " cannot be read: " + e, e);
            }

            for (var method : node.methods) {
                SyncedScan.scan(node, method, declarations);
            }
        }

        var result = new TreeMap<String, Declaration>();
        declarations.forEach((name, located) -> result.put(name, located.declaration()));
        return Collections.unmodifiableMap(result);
    }

    /**
     * Finds the declarations in one method.
     *
     * @param owner the class of the method
     * @param method the method
     * @param declarations the declarations found so far, by name, which this method adds to
     * @throws IllegalStateException if a declaration cannot be read, or differs from an earlier one of the same name
     */
    private static void scan(ClassNode owner, MethodNode method, Map<String, Located> declarations) {
        if (!SyncedScan.declares(method)) {
            return;
        }

        var where = owner.name.replace('/', '.') + "." + method.name;
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new SourceInterpreter()).analyze(owner.name, method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("the method " + where + " cannot be read: " + e.getMessage(), e);
        }

        var instructions = method.instructions.toArray();
        for (var index = 0; index < instructions.length; index++) {
            var frame = frames[index];
            if (frame == null || !SyncedScan.isDeclaration(instructions[index])) {
                continue;
            }

            var call = (MethodInsnNode) instructions[index];
            var top = frame.getStackSize();
            var name = SyncedScan.constantName(frame.getStack(top - 3), where);
            var type = SyncedScan.classLiteral(frame.getStack(top - 2), where, name);
            var declaration = new Declaration(name, call.name.equals(PER_PLAYER), type);
            var other = declarations.putIfAbsent(name, new Located(declaration, where));
            if (other != null && !other.declaration().equals(declaration)) {
                throw new IllegalStateException(other.where() + " and " + where + " declare the synced value " + name + " in different ways: "
                        + other.declaration().describe() + " and " + declaration.describe());
            }
        }
    }

    /**
     * @param method a method
     * @return {@code true} if the method calls {@link Synced#perPlayer} or {@link Synced#global}
     */
    private static boolean declares(MethodNode method) {
        for (var instruction : method.instructions) {
            if (SyncedScan.isDeclaration(instruction)) {
                return true;
            }
        }

        return false;
    }

    /**
     * @param instruction an instruction
     * @return {@code true} if it calls {@link Synced#perPlayer} or {@link Synced#global}
     */
    private static boolean isDeclaration(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals(OWNER)
                && call.desc.equals(DESCRIPTOR) && (call.name.equals(PER_PLAYER) || call.name.equals(GLOBAL));
    }

    /**
     * Reads the name of a declaration.
     *
     * @param value the source of the name on the stack
     * @param where the class and method of the declaration
     * @return the name
     * @throws IllegalStateException if the name is not a string constant, or not a valid path of a resource location
     */
    private static String constantName(SourceValue value, String where) {
        var constant = SyncedScan.single(value) instanceof LdcInsnNode ldc && ldc.cst instanceof String text ? text : null;
        if (constant == null) {
            throw new IllegalStateException("the name of the synced value that " + where + " declares is not a string constant");
        }

        if (!ResourceLocation.isValidPath(constant) || constant.length() > MAX_ID_LENGTH - Hello.MAX_ID_LENGTH - 1) {
            throw new IllegalStateException("the name \"" + constant + "\" of the synced value that " + where
                    + " declares is not a valid resource location path of at most " + (MAX_ID_LENGTH - Hello.MAX_ID_LENGTH - 1) + " characters");
        }

        return constant;
    }

    /**
     * Reads the type of a declaration. A primitive class, such as {@code int.class}, gives its box, because the value
     * is always the box.
     *
     * @param value the source of the type on the stack
     * @param where the class and method of the declaration
     * @param name the name of the value
     * @return the binary name of the class
     * @throws IllegalStateException if the type is not a class literal
     */
    private static String classLiteral(SourceValue value, String where, String name) {
        var instruction = SyncedScan.single(value);
        if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof Type type && type.getSort() == Type.OBJECT) {
            return type.getClassName();
        }

        if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC && field.name.equals("TYPE")
                && PRIMITIVE_BOXES.containsKey(field.owner)) {
            return PRIMITIVE_BOXES.get(field.owner);
        }

        throw new IllegalStateException("the type of the synced value " + name + " that " + where + " declares is not a class literal");
    }

    /**
     * @param value the source of a value on the stack
     * @return the one instruction that pushes the value, or {@code null} if more than one can
     */
    private static @Nullable AbstractInsnNode single(SourceValue value) {
        return value.insns.size() == 1 ? value.insns.iterator().next() : null;
    }

    /**
     * Checks cheaply if the bytes of a class can call {@link Synced}: its constant pool then holds the internal name of
     * the class.
     *
     * @param bytes the bytes of a class
     * @return {@code true} if the bytes hold the internal name of {@link Synced}
     */
    private static boolean mentionsSynced(byte[] bytes) {
        for (var start = 0; start <= bytes.length - MARKER.length; start++) {
            if (SyncedScan.markerAt(bytes, start)) {
                return true;
            }
        }

        return false;
    }

    /**
     * @param bytes the bytes of a class
     * @param start an index in the bytes
     * @return {@code true} if the internal name of {@link Synced} starts at the index
     */
    private static boolean markerAt(byte[] bytes, int start) {
        for (var offset = 0; offset < MARKER.length; offset++) {
            if (bytes[start + offset] != MARKER[offset]) {
                return false;
            }
        }

        return true;
    }

    /**
     * A synced value that the code of an addon declares.
     *
     * @param name the name of the value
     * @param perPlayer {@code true} for {@link Synced#perPlayer}, {@code false} for {@link Synced#global}
     * @param type the binary name of the class of the value. A primitive class gives its box.
     */
    public record Declaration(String name, boolean perPlayer, String type) {

        /**
         * @return {@code per_player} or {@code global}
         */
        public String kind() {
            return this.perPlayer ? "per_player" : "global";
        }

        /**
         * @return the kind and the type, for messages
         */
        String describe() {
            return this.kind() + " " + this.type;
        }
    }

    /**
     * A declaration and the place where the scan found it first.
     *
     * @param declaration the declaration
     * @param where the class and method of the declaration
     */
    private record Located(Declaration declaration, String where) {
    }
}
