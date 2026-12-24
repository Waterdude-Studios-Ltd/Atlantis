package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.trident.validation.AddonSourceSets;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.tools.Diagnostic;

/**
 * Checks addon message records at compile time, with the rules of {@link RecordCodec#requireSupported}:
 * <ul>
 *     <li>a class or an enum that implements {@code AddonMessage} must be a record;</li>
 *     <li>each component of a message must have a type that {@link RecordCodec} can encode, and the components of the
 *     records it holds too;</li>
 *     <li>an {@code AddonRequest} must give its reply type, and {@link RecordCodec} must be able to encode it;</li>
 *     <li>two messages of one compilation must not have the same name, which is the record name in snake case or the
 *     value of {@link MessageId}, and the name must be a valid resource location path.</li>
 * </ul>
 * In the {@code client} source set of an addon (see {@link AddonSourceSets}), each message is an error instead, because
 * a dedicated server does not have the classes of that source set, and the schema hash of the addon reads only the
 * messages of {@code main}.
 * It reads the root types of each round and the types they declare, and claims no annotation, so other processors
 * still get them. It must come first in the service file, because javac stops calling processors in a round when the
 * processors before them claim all of its annotations. It uses no class of Minecraft, because the processor path of a
 * addon build has none.
 * <p>
 * Gradle knows it as an isolating processor, not an aggregating one: javac gives a {@code *} processor every
 * annotation, also ones with source retention such as {@link Override}, and Gradle then recompiles all sources for an
 * aggregating processor. Thus, an incremental build checks only the sources that it compiles, and finds two messages
 * with one name only if it compiles both. A full build checks all messages.
 */
@NullMarked
@SupportedAnnotationTypes("*")
@SupportedOptions(AddonSourceSets.OPTION)
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public final class AddonMessageValidator extends AbstractProcessor {

    private static final String MESSAGE = "de.waterdu.atlantis.network.AddonMessage";
    private static final String REQUEST = "de.waterdu.atlantis.network.AddonRequest";
    private static final String SET = "java.util.Set";
    private static final String MAP = "java.util.Map";

    private static final Set<TypeKind> PRIMITIVES = EnumSet.of(
        TypeKind.BOOLEAN, TypeKind.BYTE, TypeKind.SHORT, TypeKind.INT, TypeKind.LONG, TypeKind.FLOAT, TypeKind.DOUBLE
    );

    private static final Set<String> KEYS = Set.of(
        "java.lang.Boolean", "java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.Long",
        "java.lang.Float", "java.lang.Double", "java.lang.String", "java.util.UUID",
        "net.minecraft.resources.ResourceLocation"
    );

    private static final Set<String> VALUES = Set.of(
        "de.waterdu.atlantis.util.text.Text", "net.minecraft.world.item.ItemStack", "net.minecraft.core.BlockPos"
    );

    private static final Set<String> CONTAINERS = Set.of("java.util.Optional", "java.util.List", SET, MAP);

    private static final String SUPPORTED = "supported: boolean, the number types and their boxes, String, enums, "
        + "UUID, Text, ItemStack, ResourceLocation, BlockPos, records, and Optional, List, Set and Map of these";

    private static final String KEY_TYPES = "set elements and map keys can only be boolean, a number type or its box, "
        + "String, UUID, an enum or ResourceLocation";

    private final Map<String, String> names = new HashMap<>();

    /**
     * Creates the processor.
     */
    public AddonMessageValidator() {
        super();
    }

    /**
     * Reports an error for each message type of the round that is not valid.
     *
     * @param annotations the annotation types of the round
     * @param roundEnv the environment of the current round
     * @return {@code false} always, so that other processors still get the annotations
     */
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        var message = this.processingEnv.getElementUtils().getTypeElement(MESSAGE);
        if (message == null) {
            return false;
        }

        var messageType = this.processingEnv.getTypeUtils().erasure(message.asType());
        var client = AddonSourceSets.isClient(this.processingEnv);
        for (var element : roundEnv.getRootElements()) {
            this.checkTypes(element, messageType, client);
        }

        return false;
    }

    /**
     * Checks the type if it is a message, and the types that it declares. In the {@code client} source set, a message
     * is an error.
     *
     * @param element a root element or a member of one
     * @param messageType the erasure of {@code AddonMessage}
     * @param client whether javac compiles the {@code client} source set of an addon
     */
    private void checkTypes(Element element, TypeMirror messageType, boolean client) {
        if (!(element instanceof TypeElement type)) {
            return;
        }

        var kind = type.getKind();
        var types = this.processingEnv.getTypeUtils();
        if (kind != ElementKind.INTERFACE && kind != ElementKind.ANNOTATION_TYPE && types.isAssignable(types.erasure(type.asType()), messageType)) {
            if (client) {
                this.error("message " + type.getQualifiedName() + " is in the client source set. Messages must be in main.", type);
            } else {
                this.checkMessage(type);
            }
        }

        for (var enclosed : type.getEnclosedElements()) {
            this.checkTypes(enclosed, messageType, client);
        }
    }

    /**
     * Checks a class that implements {@code AddonMessage}.
     *
     * @param type the class
     */
    private void checkMessage(TypeElement type) {
        var name = type.getQualifiedName().toString();
        if (type.getKind() != ElementKind.RECORD) {
            this.error("message " + name + " must be a record", type);
            return;
        }

        for (var component : type.getRecordComponents()) {
            var problem = this.problem(component.asType(), component.asType(), new HashSet<>());
            if (problem != null) {
                this.error("component " + component.getSimpleName() + " of message " + name + " " + problem.text(), component);
            }
        }

        this.checkReply(type, name);
        this.checkName(type, name);
    }

    /**
     * Checks the reply type of a message if it is an {@code AddonRequest}.
     *
     * @param type the message record
     * @param name the qualified name of the record
     */
    private void checkReply(TypeElement type, String name) {
        var request = this.processingEnv.getElementUtils().getTypeElement(REQUEST);
        var types = this.processingEnv.getTypeUtils();
        if (request == null || !types.isAssignable(types.erasure(type.asType()), types.erasure(request.asType()))) {
            return;
        }

        var reply = this.replyType(type.asType(), request);
        if (reply == null) {
            this.error("request " + name + " must give the type of its reply, such as AddonRequest<Integer>", type);
            return;
        }

        var problem = this.problem(reply, reply, new HashSet<>());
        if (problem != null) {
            this.error("the reply of request " + name + " " + problem.text(), type);
        }
    }

    /**
     * Checks that the name of a message is a valid path, and that no other message of the compilation has it.
     *
     * @param type the message record
     * @param name the qualified name of the record
     */
    private void checkName(TypeElement type, String name) {
        var annotation = type.getAnnotation(MessageId.class);
        var path = annotation == null ? MessageNames.snakeCase(type.getSimpleName().toString()) : annotation.value();
        if (!MessageNames.isValidPath(path)) {
            this.error("the name \"" + path + "\" of message " + name + " is not a valid resource location path; give the "
                + "message a name with @MessageId", type);
            return;
        }

        var first = this.names.putIfAbsent(path, name);
        if (first != null && !first.equals(name)) {
            this.error("message " + name + " has the ID " + path + " of message " + first + "; give one of them a name of "
                + "its own with @MessageId", type);
        }
    }

    /**
     * Finds the type argument of {@code AddonRequest} in the supertypes of a type.
     *
     * @param type the type
     * @param request the element of {@code AddonRequest}
     * @return the reply type, or {@code null} if the type uses {@code AddonRequest} as a raw type
     */
    private @Nullable TypeMirror replyType(TypeMirror type, TypeElement request) {
        for (var supertype : this.processingEnv.getTypeUtils().directSupertypes(type)) {
            if (supertype instanceof DeclaredType declared && declared.asElement().equals(request)) {
                return declared.getTypeArguments().isEmpty() ? null : declared.getTypeArguments().getFirst();
            }

            var reply = this.replyType(supertype, request);
            if (reply != null) {
                return reply;
            }
        }

        return null;
    }

    /**
     * Checks a type and the types it holds.
     *
     * @param type the type to check
     * @param whole the type of the component or reply that holds the type
     * @param checked the qualified names of the records that are already checked
     * @return the problem, or {@code null} if a codec can encode the type
     */
    private @Nullable Problem problem(TypeMirror type, TypeMirror whole, Set<String> checked) {
        var kind = type.getKind();
        if (kind == TypeKind.ERROR) {
            return null;
        }

        if (kind.isPrimitive()) {
            return PRIMITIVES.contains(kind) ? null : Problem.unsupported(type, whole);
        }

        if (!(type instanceof DeclaredType declared) || kind != TypeKind.DECLARED) {
            return Problem.unsupported(type, whole);
        }

        var element = (TypeElement) declared.asElement();
        var name = element.getQualifiedName().toString();
        var arguments = declared.getTypeArguments();
        if (arguments.isEmpty()) {
            return this.problemOfClass(element, name, type, whole, checked);
        }

        if (!CONTAINERS.contains(name)) {
            return Problem.unsupported(type, whole);
        }

        if ((name.equals(SET) || name.equals(MAP)) && !isKeyType(arguments.getFirst())) {
            return new Problem("has the unsupported set element or map key type " + typeName(arguments.getFirst()) + " in "
                + typeName(whole), true);
        }

        for (var argument : arguments) {
            var problem = this.problem(argument, whole, checked);
            if (problem != null) {
                return problem;
            }
        }

        return null;
    }

    /**
     * Checks a class or a raw type: a leaf type, an enum, or a record whose components a codec can encode.
     *
     * @param element the element of the class
     * @param name the qualified name of the class
     * @param type the type to check
     * @param whole the type of the component or reply that holds the type
     * @param checked the qualified names of the records that are already checked
     * @return the problem, or {@code null} if a codec can encode the type
     */
    private @Nullable Problem problemOfClass(TypeElement element, String name, TypeMirror type, TypeMirror whole, Set<String> checked) {
        if (KEYS.contains(name) || VALUES.contains(name) || element.getKind() == ElementKind.ENUM) {
            return null;
        }

        if (element.getKind() != ElementKind.RECORD) {
            return Problem.unsupported(type, whole);
        }

        if (!checked.add(name)) {
            return null;
        }

        for (var component : element.getRecordComponents()) {
            var componentType = component.asType();
            var problem = this.problem(componentType, componentType, checked);
            if (problem != null) {
                return new Problem(problem.message() + " in component " + component.getSimpleName() + " of record " + name, problem.key());
            }
        }

        return null;
    }

    /**
     * Prints an error on the element.
     *
     * @param message the message
     * @param element the element to report the error on
     */
    private void error(String message, Element element) {
        this.processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
    }

    /**
     * @param type a type argument of a set or a map
     * @return whether the type can be a set element or a map key
     */
    private static boolean isKeyType(TypeMirror type) {
        if (!(type instanceof DeclaredType declared) || type.getKind() != TypeKind.DECLARED || !declared.getTypeArguments().isEmpty()) {
            return false;
        }

        var element = (TypeElement) declared.asElement();
        return element.getKind() == ElementKind.ENUM || KEYS.contains(element.getQualifiedName().toString());
    }

    /**
     * Gives the name of a type without its type annotations.
     *
     * @param type the type
     * @return the qualified name of a declared type with its type arguments, or the name of another type
     */
    private static String typeName(TypeMirror type) {
        return switch (type) {
            case DeclaredType declared when type.getKind() == TypeKind.DECLARED -> {
                var name = ((TypeElement) declared.asElement()).getQualifiedName().toString();
                if (declared.getTypeArguments().isEmpty()) {
                    yield name;
                }

                var arguments = new ArrayList<String>();
                for (var argument : declared.getTypeArguments()) {
                    arguments.add(typeName(argument));
                }

                yield name + "<" + String.join(", ", arguments) + ">";
            }
            case ArrayType array -> typeName(array.getComponentType()) + "[]";
            case TypeVariable variable -> variable.asElement().getSimpleName().toString();
            case WildcardType wildcard when wildcard.getExtendsBound() != null -> "? extends " + typeName(wildcard.getExtendsBound());
            case WildcardType wildcard when wildcard.getSuperBound() != null -> "? super " + typeName(wildcard.getSuperBound());
            case WildcardType wildcard -> "?";
            default -> type.getKind().isPrimitive() ? type.getKind().name().toLowerCase(Locale.ROOT) : type.toString();
        };
    }

    /**
     * A type that a codec cannot encode.
     *
     * @param message the description of the type and where it is, which starts with {@code has the unsupported}
     * @param key whether the type is a set element or a map key that is not a key type
     */
    private record Problem(String message, boolean key) {

        /**
         * Gives the problem of a type that is not supported.
         *
         * @param type the type
         * @param whole the type of the component or reply that holds the type
         * @return the problem
         */
        static Problem unsupported(TypeMirror type, TypeMirror whole) {
            var in = type == whole ? "" : " in " + typeName(whole);
            return new Problem("has the unsupported type " + typeName(type) + in, false);
        }

        /**
         * @return the message with the types that are supported
         */
        String text() {
            return this.message + "; " + (this.key ? KEY_TYPES : SUPPORTED);
        }
    }
}
