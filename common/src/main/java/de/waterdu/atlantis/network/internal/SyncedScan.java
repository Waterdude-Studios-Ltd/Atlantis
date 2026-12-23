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
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds the synced values that the code of one generation of an addon declares, from the bytes of its classes, without
 * loading them. A declaration is a call of {@link Synced#perPlayer} or {@link Synced#global} whose name is a string
 * constant and whose type is a class literal, such as {@code Synced.perPlayer("points", Integer.class, 0)}.
 * Each can also come through local variables that are each set once from it, as javac and kotlinc make for a local
 * variable, an inlined function or a stack that a {@code try} in an expression spills. The default value can be any
 * expression, because it is not part of the schema.
 * <p>
 * The scan lets {@link AddonSchemas} put the synced values of an addon into its schema hash before the code of the
 * addon runs, also for a generation that is not loaded, such as the next generation of a reload. A call that the scan
 * cannot read is skipped and given in {@link Result#skipped()}: the declaration then refuses it when it runs, because
 * it is not in the schema. Two declarations of one name with another kind or type make the scan fail.
 */
public final class SyncedScan {

    /**
     * The longest ID of a synced value, {@code <addon id>:<name>}, in characters.
     */
    public static final int MAX_ID_LENGTH = MessageRegistry.MAX_ID_LENGTH;

    /**
     * The rule for a declaration that the scan can read, for the messages of a declaration that it cannot read.
     */
    public static final String RULE = "Declare a synced value in the setup method of its addon with a name that is a string constant and a type that is a "
            + "class literal, each given directly or through a local variable that is set once, such as "
            + "Synced.perPlayer(\"points\", Integer.class, 0)";

    private static final String OWNER = Type.getInternalName(Synced.class);
    private static final String ARGUMENTS = "(" + Type.getDescriptor(String.class) + Type.getDescriptor(Class.class) + Type.getDescriptor(Object.class) + ")";
    private static final String OLD_ARGUMENTS = "(" + Type.getDescriptor(String.class) + ARGUMENTS.substring(1);
    private static final String PER_PLAYER = "perPlayer";
    private static final String GLOBAL = "global";
    private static final int MAX_HOPS = 4;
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
     * @return the declarations, and the calls that the scan could not read
     * @throws ScanException if two declarations of one name differ in kind or type
     */
    public static Result scan(AddonSource source, Collection<String> classNames) {
        var declarations = new TreeMap<String, Located>();
        var skipped = new ArrayList<String>();
        for (var className : new TreeSet<>(classNames)) {
            var bytes = source.classBytes(className);
            if (bytes == null || !SyncedScan.mentionsSynced(bytes)) {
                continue;
            }

            var node = new ClassNode();
            try {
                new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (RuntimeException e) {
                skipped.add("the class " + className + " cannot be read: " + e);
                continue;
            }

            for (var method : node.methods) {
                SyncedScan.scan(node, method, declarations, skipped);
            }
        }

        var result = new TreeMap<String, Declaration>();
        declarations.forEach((name, located) -> result.put(name, located.declaration()));
        return new Result(Collections.unmodifiableMap(result), List.copyOf(skipped));
    }

    /**
     * Finds the declarations in one method.
     *
     * @param owner the class of the method
     * @param method the method
     * @param declarations the declarations found so far, by name, which this method adds to
     * @param skipped the calls that the scan could not read, which this method adds to
     * @throws ScanException if a declaration differs from an earlier one of the same name
     */
    private static void scan(ClassNode owner, MethodNode method, Map<String, Located> declarations, List<String> skipped) {
        if (!SyncedScan.declares(method)) {
            return;
        }

        var where = owner.name.replace('/', '.') + "." + method.name;
        for (var instruction : method.instructions) {
            if (SyncedScan.isCall(instruction, OLD_ARGUMENTS)) {
                skipped.add(where + " was compiled against an Atlantis in which the first argument was the ID of the addon. Remove that argument and compile the addon again");
            }
        }

        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new SourceInterpreter()).analyze(owner.name, method);
        } catch (AnalyzerException e) {
            skipped.add(where + " cannot be read: " + e.getMessage());
            return;
        }

        var instructions = method.instructions.toArray();
        for (var index = 0; index < instructions.length; index++) {
            var frame = frames[index];
            if (frame == null || !SyncedScan.isDeclaration(instructions[index])) {
                continue;
            }

            var call = (MethodInsnNode) instructions[index];
            var top = frame.getStackSize();
            var name = SyncedScan.constantName(SyncedScan.resolve(frame.getStack(top - 3), frames, method));
            if (name == null) {
                skipped.add(where + " declares a synced value whose name is not a string constant");
                continue;
            }

            if (!ResourceLocation.isValidPath(name) || name.length() > MAX_ID_LENGTH - Hello.MAX_ID_LENGTH - 1) {
                skipped.add(where + " declares the synced value \"" + name + "\", whose name is not a valid resource location path of at most "
                        + (MAX_ID_LENGTH - Hello.MAX_ID_LENGTH - 1) + " characters");
                continue;
            }

            var type = SyncedScan.resolve(frame.getStack(top - 2), frames, method);
            if (type instanceof LdcInsnNode ldc && ldc.cst instanceof Type array && array.getSort() == Type.ARRAY) {
                skipped.add(where + " declares the synced value " + name + " with an array type, which is not supported. Use a List in a record");
                continue;
            }

            var typeName = SyncedScan.classLiteral(type);
            if (typeName == null) {
                skipped.add(where + " declares the synced value " + name + " with a type that is not a class literal");
                continue;
            }

            var declaration = new Declaration(name, call.name.equals(PER_PLAYER), typeName);
            var other = declarations.putIfAbsent(name, new Located(declaration, where));
            if (other != null && !other.declaration().equals(declaration)) {
                throw new ScanException(other.where() + " and " + where + " declare the synced value " + name + " in different ways: "
                        + other.declaration().describe() + " and " + declaration.describe());
            }
        }
    }

    /**
     * @param method a method
     * @return {@code true} if the method calls {@link Synced#perPlayer} or {@link Synced#global}, also in the old form with
     *     the ID of the addon
     */
    private static boolean declares(MethodNode method) {
        for (var instruction : method.instructions) {
            if (SyncedScan.isDeclaration(instruction) || SyncedScan.isCall(instruction, OLD_ARGUMENTS)) {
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
        return SyncedScan.isCall(instruction, ARGUMENTS);
    }

    /**
     * @param instruction an instruction
     * @param arguments the descriptors of the arguments
     * @return {@code true} if it calls a method of {@link Synced} with the name of a declaration and the arguments
     */
    private static boolean isCall(AbstractInsnNode instruction, String arguments) {
        return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals(OWNER)
                && call.desc.startsWith(arguments) && (call.name.equals(PER_PLAYER) || call.name.equals(GLOBAL));
    }

    /**
     * Finds the instruction that pushes a value, through local variables that are each set once, at most
     * {@value #MAX_HOPS} of them.
     *
     * @param value the source of the value on the stack
     * @param frames the frames of the method
     * @param method the method
     * @return the instruction, or {@code null} if more than one instruction can push the value
     */
    private static @Nullable AbstractInsnNode resolve(SourceValue value, Frame<SourceValue>[] frames, MethodNode method) {
        var instruction = SyncedScan.single(value);
        for (var hop = 0; hop < MAX_HOPS && instruction instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD; hop++) {
            var loadFrame = frames[method.instructions.indexOf(load)];
            var store = loadFrame == null ? null : SyncedScan.single(loadFrame.getLocal(load.var));
            if (!(store instanceof VarInsnNode stored) || stored.getOpcode() != Opcodes.ASTORE) {
                return null;
            }

            var storeFrame = frames[method.instructions.indexOf(stored)];
            instruction = storeFrame == null ? null : SyncedScan.single(storeFrame.getStack(storeFrame.getStackSize() - 1));
        }

        return instruction;
    }

    /**
     * @param instruction the instruction that pushes the name of a declaration, or {@code null}
     * @return the name, or {@code null} if the instruction does not push a string constant
     */
    private static @Nullable String constantName(@Nullable AbstractInsnNode instruction) {
        return instruction instanceof LdcInsnNode ldc && ldc.cst instanceof String text ? text : null;
    }

    /**
     * Reads the type of a declaration. A primitive class, such as {@code int.class}, gives its box, because the value
     * is always the box.
     *
     * @param instruction the instruction that pushes the type of a declaration, or {@code null}
     * @return the binary name of the class, or {@code null} if the instruction does not push a class literal
     */
    private static @Nullable String classLiteral(@Nullable AbstractInsnNode instruction) {
        if (instruction instanceof LdcInsnNode ldc && ldc.cst instanceof Type type && type.getSort() == Type.OBJECT) {
            return type.getClassName();
        }

        if (instruction instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC && field.name.equals("TYPE")) {
            return PRIMITIVE_BOXES.get(field.owner);
        }

        return null;
    }

    /**
     * @param value the source of a value on the stack or in a local variable
     * @return the one instruction that pushes or stores the value, or {@code null} if there is not exactly one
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
     * What the scan of a generation found.
     *
     * @param declarations the declarations by name, sorted by name
     * @param skipped the calls that the scan could not read, each with its class and method and the reason
     */
    public record Result(Map<String, Declaration> declarations, List<String> skipped) {}

    /**
     * Two declarations of one name that differ in kind or type.
     */
    public static final class ScanException extends IllegalStateException {

        /**
         * Creates the exception.
         *
         * @param message the declarations and how they differ
         */
        ScanException(String message) {
            super(message);
        }
    }

    /**
     * A declaration and the place where the scan found it first.
     *
     * @param declaration the declaration
     * @param where the class and method of the declaration
     */
    private record Located(Declaration declaration, String where) {}
}
