package de.waterdu.atlantis.network.internal;

import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Finds the synced values that the code of one generation of an addon declares, from the bytes of its classes, without
 * loading them. A declaration is a call of {@link de.waterdu.atlantis.network.Synced#perPlayer} or
 * {@link de.waterdu.atlantis.network.Synced#global} whose name is a string constant and whose type is a class literal,
 * such as {@code Synced.perPlayer("points", Integer.class, 0)}.
 * Each can also come through local variables that are each set once from it, as javac and kotlinc make for a local
 * variable, an inlined function or a stack that a {@code try} in an expression spills. The default value can be any
 * expression, because it is not part of the schema.
 * <p>
 * The scan lets {@code AddonSchemas} put the synced values of an addon into its schema hash before the code of the
 * addon runs, also for a generation that is not loaded, such as the next generation of a reload. A call that the scan
 * cannot read is skipped and given in {@link Result#skipped()}: the declaration then refuses it when it runs, because
 * it is not in the schema. Two declarations of one name with another kind or type make the scan fail.
 * <p>
 * The own code of a Kotlin inline function is an exception, because kotlinc copies it to each Kotlin call, where the
 * scan reads it. A declaration there that needs the arguments of the call is left out without an entry in
 * {@link Result#skipped()}. The same holds for a type that is a reified type parameter, also with a constant name. Java
 * code or a function reference that calls such a function gets the refusal of the declaration when it runs.
 * <p>
 * The addon plugin compiles this file too ({@code copySyncedScan} in {@code addon-gradle}), so that the build of an
 * addon fails for what the scan cannot read. So this class uses only the JDK, ASM and the jspecify annotations.
 */
public final class SyncedScan {

    /**
     * The longest ID of a synced value, {@code <addon id>:<name>}, in characters.
     */
    public static final int MAX_ID_LENGTH = 256;

    /**
     * The rule for a declaration that the scan can read, for the messages of a declaration that it cannot read.
     */
    public static final String RULE = "Declare a synced value in the setup method of its addon with a name that is a string constant and a type that is a "
            + "class literal, each given directly or through a local variable of the same method that is set once, such as "
            + "Synced.perPlayer(\"points\", Integer.class, 0)";

    /**
     * The longest name of a synced value, in characters: what the longest addon ID leaves of {@link #MAX_ID_LENGTH}.
     */
    static final int MAX_NAME_LENGTH = MAX_ID_LENGTH - 64 - 1;

    private static final String OWNER = "de/waterdu/atlantis/network/Synced";
    private static final Set<String> OWNERS = Set.of(OWNER, OWNER + "$PerPlayer", OWNER + "$Global");
    private static final String ARGUMENTS = "(Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Object;)";
    private static final String OLD_ARGUMENTS = "(Ljava/lang/String;" + ARGUMENTS.substring(1);
    private static final String PER_PLAYER = "perPlayer";
    private static final String GLOBAL = "global";
    private static final String INLINE_MARKER = "$i$f$";
    private static final String DEFAULT_ARGUMENTS = "$default";
    private static final String FOR_INLINE = "$$forInline";
    private static final String KOTLIN_INTRINSICS = "/jvm/internal/Intrinsics";
    private static final String REIFIED_MARKER = "reifiedOperationMarker";
    private static final String REIFIED_MARKER_DESCRIPTOR = "(ILjava/lang/String;)V";
    private static final String KOTLIN_CALLS = "*S KotlinDebug";
    private static final Pattern CALL_LINES = Pattern.compile("^(\\d+)#\\d+:(\\d+)(?:,(\\d+))?$", Pattern.MULTILINE);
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
    private SyncedScan() {}

    /**
     * Finds the synced values that classes declare.
     *
     * @param source gives the bytes of a class of the generation by its binary name, or {@code null} if it has no such
     *     class
     * @param classNames the binary names of the classes of the generation
     * @return the declarations, and the calls that the scan could not read
     * @throws ScanException if two declarations of one name differ in kind or type
     */
    public static Result scan(Function<String, byte @Nullable []> source, Collection<String> classNames) {
        var declarations = new TreeMap<String, Located>();
        var skipped = new ArrayList<String>();
        for (var className : new TreeSet<>(classNames)) {
            var bytes = source.apply(className);
            if (bytes == null || !SyncedScan.mentionsSynced(bytes)) {
                continue;
            }

            ClassNode node;
            try {
                node = SyncedScan.read(bytes);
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
     * Reads a class with its debug information, which gives the lines and the marks of inline functions. If only the debug
     * information is broken, such as in an obfuscated jar, it reads the class without it.
     *
     * @param bytes the bytes of the class
     * @return the class, without frames
     * @throws RuntimeException if the class cannot be read
     */
    public static ClassNode read(byte[] bytes) {
        var reader = new ClassReader(bytes);
        try {
            var node = new ClassNode();
            reader.accept(node, ClassReader.SKIP_FRAMES);
            return node;
        } catch (RuntimeException e) {
            var node = new ClassNode();
            reader.accept(node, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            return node;
        }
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

        var inMethod = owner.name.replace('/', '.') + "." + method.name;
        for (var instruction : method.instructions) {
            if (SyncedScan.isCall(instruction, OLD_ARGUMENTS)) {
                skipped.add(inMethod + SyncedScan.location(owner, instruction)
                        + " was compiled against an Atlantis in which the first argument was the ID of the addon. Remove that argument and compile the addon again");
            }
        }

        Frame<SourceValue>[] frames;
        try {
            frames = SyncedScan.frames(owner.name, method);
        } catch (AnalyzerException e) {
            skipped.add(inMethod + " cannot be read: " + e.getMessage());
            return;
        }

        var inlined = SyncedScan.isInlineFunction(method);
        var instructions = method.instructions.toArray();
        for (var index = 0; index < instructions.length; index++) {
            var frame = frames[index];
            if (frame == null || !SyncedScan.isDeclaration(instructions[index])) {
                continue;
            }

            var where = inMethod + SyncedScan.location(owner, instructions[index]);
            if (!(instructions[index] instanceof MethodInsnNode call)) {
                skipped.add(where + " declares a synced value through a method reference");
                continue;
            }

            var top = frame.getStackSize();
            var type = SyncedScan.origin(frame.getStack(top - 2));
            if (SyncedScan.isReified(type)) {
                continue;
            }

            var name = SyncedScan.constantName(SyncedScan.origin(frame.getStack(top - 3)));
            if (name == null) {
                if (!inlined) {
                    skipped.add(where + " declares a synced value whose name is not a string constant");
                }
                continue;
            }

            if (!SyncedScan.isValidPath(name) || name.length() > MAX_NAME_LENGTH) {
                skipped.add(where + " declares the synced value \"" + name + "\", whose name is not a valid resource location path of at most "
                        + MAX_NAME_LENGTH + " characters");
                continue;
            }

            if (type instanceof LdcInsnNode ldc && ldc.cst instanceof Type array && array.getSort() == Type.ARRAY) {
                skipped.add(where + " declares the synced value " + name + " with an array type, which is not supported. Use a List in a record");
                continue;
            }

            var typeName = SyncedScan.classLiteral(type);
            if (typeName == null) {
                if (!inlined) {
                    skipped.add(where + " declares the synced value " + name + " with a type that is not a class literal");
                }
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
     * @return {@code true} if the method calls or references {@link de.waterdu.atlantis.network.Synced#perPlayer} or
     *     {@link de.waterdu.atlantis.network.Synced#global}, also in the old form with the ID of the addon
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
     * @return {@code true} if it calls or references {@link de.waterdu.atlantis.network.Synced#perPlayer} or
     *     {@link de.waterdu.atlantis.network.Synced#global}
     */
    private static boolean isDeclaration(AbstractInsnNode instruction) {
        return SyncedScan.isCall(instruction, ARGUMENTS);
    }

    /**
     * Checks if an instruction calls or references a method of {@code Synced} that declares a value.
     *
     * @param instruction an instruction
     * @param arguments the descriptors of the arguments
     * @return {@code true} if the method has the name of a declaration and the arguments
     */
    private static boolean isCall(AbstractInsnNode instruction, String arguments) {
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            return Arrays.stream(dynamic.bsmArgs).anyMatch(argument -> argument instanceof Handle handle && handle.getDesc().startsWith(arguments)
                    && SyncedScan.isDeclaration(handle.getOwner(), handle.getName()));
        }
        return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.desc.startsWith(arguments) && SyncedScan.isDeclaration(call.owner, call.name);
    }

    /**
     * Checks if a method declares a synced value. A call can also name one of the nested classes of {@code Synced},
     * such as {@code Synced.Global.global(...)}.
     *
     * @param owner the internal name of the class of the method
     * @param name the name of the method
     * @return {@code true} if it is {@link de.waterdu.atlantis.network.Synced#perPlayer} or
     *     {@link de.waterdu.atlantis.network.Synced#global}
     */
    public static boolean isDeclaration(String owner, String name) {
        return OWNERS.contains(owner) && (name.equals(PER_PLAYER) || name.equals(GLOBAL));
    }

    /**
     * Checks if a method is the own code of a Kotlin inline function. kotlinc copies this code to each Kotlin call, where
     * the scan reads it with the arguments of the call, so a declaration that needs these arguments is no mistake here.
     * kotlinc marks the code with a local variable that has the name of the function, in the first slot after the
     * parameters. A copy has the same variable in a later slot, after the arguments of the call, so a method that calls an
     * inline function of its own name is not one. Two kinds of methods that kotlinc adds have the variable in another slot:
     * the bridge for default arguments, and an overload for Java, which has no line numbers. For a function that can
     * suspend, kotlinc writes the code a second time in a method with another suffix.
     *
     * @param method a method
     * @return {@code true} if the method is an inline function
     */
    private static boolean isInlineFunction(MethodNode method) {
        var marker = INLINE_MARKER + method.name.replace(FOR_INLINE, "").replace(DEFAULT_ARGUMENTS, "");
        var isAdded = method.name.endsWith(DEFAULT_ARGUMENTS) || Arrays.stream(method.instructions.toArray()).noneMatch(LineNumberNode.class::isInstance);
        var isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        var slot = (Type.getArgumentsAndReturnSizes(method.desc) >> 2) - (isStatic ? 1 : 0);
        return method.localVariables != null && method.localVariables.stream().anyMatch(variable -> variable.name.equals(marker) && (isAdded || variable.index == slot));
    }

    /**
     * Checks if the type of a declaration is a reified type parameter of a Kotlin inline function. kotlinc puts a mark in
     * front of the class literal {@code Object.class} there. In the copy for a call, the real type takes its place and the
     * mark is gone, so code with the mark never runs. The jar of an addon can hold the Kotlin standard library in another
     * package.
     *
     * @param type the instruction that pushes the type of a declaration, or {@code null}
     * @return {@code true} if the mark is directly in front of the instruction
     */
    private static boolean isReified(@Nullable AbstractInsnNode type) {
        var previous = type == null ? null : type.getPrevious();
        while (previous != null && previous.getOpcode() < 0) {
            previous = previous.getPrevious();
        }

        return previous instanceof MethodInsnNode call && call.owner.endsWith(KOTLIN_INTRINSICS) && call.name.equals(REIFIED_MARKER)
                && call.desc.equals(REIFIED_MARKER_DESCRIPTOR);
    }

    /**
     * Gives the place of an instruction in the source, in the form of a stack trace, which an IDE shows as a link.
     *
     * @param owner the class of the instruction
     * @param instruction the instruction
     * @return the source file and the line, with a space in front, or an empty string if the class does not have them
     */
    public static String location(ClassNode owner, AbstractInsnNode instruction) {
        var current = instruction;
        while (current != null && !(current instanceof LineNumberNode)) {
            current = current.getPrevious();
        }

        return owner.sourceFile != null && current instanceof LineNumberNode line ? " (" + owner.sourceFile + ":" + SyncedScan.callLine(owner, line.line) + ")" : "";
    }

    /**
     * Gives the line of the call for code that kotlinc copied from an inline function. Such code has lines after the end
     * of the file, and the {@code KotlinDebug} part of the source map of the class (JSR-45) maps them to the calls.
     *
     * @param owner the class
     * @param line a line in the bytecode of the class
     * @return the line in the source file
     */
    private static int callLine(ClassNode owner, int line) {
        var start = owner.sourceDebug == null ? -1 : owner.sourceDebug.indexOf(KOTLIN_CALLS);
        if (start < 0) {
            return line;
        }

        var matcher = CALL_LINES.matcher(owner.sourceDebug);
        for (var found = matcher.find(start); found; found = matcher.find()) {
            var first = Integer.parseInt(matcher.group(2));
            var count = matcher.group(3) == null ? 1 : Integer.parseInt(matcher.group(3));
            if (line >= first && line < first + count) {
                return Integer.parseInt(matcher.group(1));
            }
        }

        return line;
    }

    /**
     * Checks a name with the rule of Minecraft for the path of a resource location.
     *
     * @param name the name of a synced value
     * @return {@code true} if each character is valid
     */
    static boolean isValidPath(String name) {
        return name.chars().allMatch(character -> character >= 'a' && character <= 'z' || character >= '0' && character <= '9' || "_-./".indexOf(character) >= 0);
    }

    /**
     * Finds the instructions that can push each value of a method. A copy of a value, such as through a local variable,
     * keeps the instruction that pushed the value first. So the result does not depend on the version of ASM, whose
     * own {@link SourceInterpreter} gives other instructions for copies since 9.7.1.
     *
     * @param owner the internal name of the class of the method
     * @param method the method
     * @return the frame before each instruction, {@code null} for one that never runs
     * @throws AnalyzerException if the code of the method is not valid
     */
    public static Frame<SourceValue>[] frames(String owner, MethodNode method) throws AnalyzerException {
        return new Analyzer<>(new OriginInterpreter()).analyze(owner, method);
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
     * @param value a value of a frame of {@link #frames}
     * @return the one instruction that pushes the value, or {@code null} if there is not exactly one
     */
    public static @Nullable AbstractInsnNode origin(SourceValue value) {
        return value.insns.size() == 1 ? value.insns.iterator().next() : null;
    }

    /**
     * Checks cheaply if the bytes of a class can call {@code Synced}: its constant pool then holds the internal name of
     * the class.
     *
     * @param bytes the bytes of a class
     * @return {@code true} if the bytes hold the internal name of {@code Synced}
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
     * @return {@code true} if the internal name of {@code Synced} starts at the index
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
     * Finds the instruction that pushes each value, through every copy of the value. A value that no instruction of the
     * method pushes, such as a parameter, has {@link #OUTSIDE} as its instruction, so that a parameter that the method
     * sets in some cases is not taken for a constant.
     */
    private static final class OriginInterpreter extends SourceInterpreter {

        private static final AbstractInsnNode OUTSIDE = new InsnNode(Opcodes.NOP);

        /**
         * Creates the interpreter.
         */
        private OriginInterpreter() {
            super(Opcodes.ASM9);
        }

        /**
         * Keeps the source of a value that an instruction copies, loads or stores.
         *
         * @param instruction the instruction
         * @param value the value
         * @return the value
         */
        @Override
        public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
            return value;
        }

        /**
         * Keeps the source of a value that an instruction casts to another type.
         *
         * @param instruction the instruction
         * @param value the value
         * @return the value for a cast, or the result of the instruction
         */
        @Override
        public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
            return instruction.getOpcode() == Opcodes.CHECKCAST ? value : super.unaryOperation(instruction, value);
        }

        /**
         * Gives the value of a parameter, or of {@code this}.
         *
         * @param isInstanceMethod {@code true} if the method is not static
         * @param local the index of the local variable
         * @param type the type of the parameter
         * @return the value
         */
        @Override
        public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return new SourceValue(type.getSize(), OUTSIDE);
        }

        /**
         * Gives the value of an exception that a handler catches.
         *
         * @param block the block of the handler
         * @param handler the frame of the handler
         * @param type the type of the exception
         * @return the value
         */
        @Override
        public SourceValue newExceptionValue(TryCatchBlockNode block, Frame<SourceValue> handler, Type type) {
            return new SourceValue(type.getSize(), OUTSIDE);
        }
    }

    /**
     * A synced value that the code of an addon declares.
     *
     * @param name the name of the value
     * @param perPlayer {@code true} for {@link de.waterdu.atlantis.network.Synced#perPlayer}, {@code false} for
     *     {@link de.waterdu.atlantis.network.Synced#global}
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
