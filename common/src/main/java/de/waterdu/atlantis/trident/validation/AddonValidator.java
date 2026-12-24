package de.waterdu.atlantis.trident.validation;

import de.waterdu.atlantis.trident.Addon;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

/**
 * Checks {@link Addon} classes and the methods that Trident calls on them at compile time:
 * <ul>
 *     <li>{@link Addon.Setup} and {@link Addon.Teardown} must be static, no-argument {@code void} methods;</li>
 *     <li>{@link Addon.Persist} must be a static, no-argument method that returns a {@value #COMPOUND_TAG} or a
 *     {@value #JSON_ELEMENT};</li>
 *     <li>{@link Addon.Restore} must be a static method with one {@value #COMPOUND_TAG} or {@value #JSON_ELEMENT}
 *     parameter, of the type that {@link Addon.Persist} returns if the class has both.</li>
 * </ul>
 * All of these must be declared in an {@link Addon} class, and an {@link Addon} class must have at most one method with
 * each annotation. In the {@code client} source set of an addon (see {@link AddonSourceSets}), each of these annotations
 * is an error, because Trident finds and calls them only in {@code main}.
 * <p>
 * {@link Addon.Client} is the other way around: it must be a static, no-argument {@code void} method in the
 * {@code client} source set, in any class, and a compilation has at most one. In {@code main}, it is an error, because
 * Trident looks for it only in the client classes.
 */
@SupportedAnnotationTypes({
        "de.waterdu.atlantis.trident.Addon",
        "de.waterdu.atlantis.trident.Addon.Setup",
        "de.waterdu.atlantis.trident.Addon.Teardown",
        "de.waterdu.atlantis.trident.Addon.Persist",
        "de.waterdu.atlantis.trident.Addon.Restore",
        "de.waterdu.atlantis.trident.Addon.Client"
})
@SupportedOptions(AddonSourceSets.OPTION)
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public final class AddonValidator extends AbstractProcessor {

    private static final String COMPOUND_TAG = "net.minecraft.nbt.CompoundTag";
    private static final String JSON_ELEMENT = "com.google.gson.JsonElement";

    private static final List<Class<? extends Annotation>> ANNOTATIONS = List.of(
            Addon.class, Addon.Setup.class, Addon.Teardown.class, Addon.Persist.class, Addon.Restore.class
    );

    /**
     * Creates the processor.
     */
    public AddonValidator() {
        super();
    }

    /**
     * Reports an error for each annotated method that is not valid and for each {@link Addon} class with more than
     * one method with the same annotation. It reports a warning for each {@link Addon} class with no setup method. In
     * the {@code client} source set, it reports an error for each element with one of the other annotations instead,
     * and checks the {@link Addon.Client} methods. In {@code main}, each {@link Addon.Client} method is an error.
     *
     * @param annotations the annotation types to process
     * @param roundEnv the environment of the current round
     * @return {@code true} always, so that no other processor claims the annotations
     */
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        if (AddonSourceSets.isClient(this.processingEnv)) {
            this.refuseClientElements(roundEnv);
            this.checkClientMethods(roundEnv);
            return true;
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Client.class)) {
            this.error("@Addon.Client method " + AddonValidator.qualifiedName(element) + " is in the main source set. It must be in client.", element);
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Setup.class)) {
            this.checkVoidMethod((ExecutableElement) element, "setup");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Teardown.class)) {
            this.checkVoidMethod((ExecutableElement) element, "teardown");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Persist.class)) {
            var method = (ExecutableElement) element;
            if (!method.getModifiers().contains(Modifier.STATIC) || !method.getParameters().isEmpty() || !AddonValidator.isStateType(method.getReturnType())) {
                this.error("persist must be a static method with no parameters that returns " + COMPOUND_TAG + " or " + JSON_ELEMENT, method);
            }

            this.checkInAddonClass(method, "persist");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Restore.class)) {
            var method = (ExecutableElement) element;
            if (!method.getModifiers().contains(Modifier.STATIC) || method.getParameters().size() != 1 || !AddonValidator.isStateType(method.getParameters().getFirst().asType())) {
                this.error("restore must be a static method with one " + COMPOUND_TAG + " or " + JSON_ELEMENT + " parameter", method);
            }

            this.checkInAddonClass(method, "restore");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Addon.class)) {
            var setups = AddonValidator.count(element, Addon.Setup.class);
            if (setups == 0) {
                this.processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "addon class has no @Addon.Setup method", element);
            } else if (setups > 1) {
                this.error("addon class has more than one @Addon.Setup method", element);
            }

            if (AddonValidator.count(element, Addon.Teardown.class) > 1) {
                this.error("addon class has more than one @Addon.Teardown method", element);
            }

            if (AddonValidator.count(element, Addon.Persist.class) > 1) {
                this.error("addon class has more than one @Addon.Persist method", element);
            }

            if (AddonValidator.count(element, Addon.Restore.class) > 1) {
                this.error("addon class has more than one @Addon.Restore method", element);
            }

            this.checkStateTypesMatch(element);
        }

        return true;
    }

    /**
     * Reports an error for each element of the round with an annotation of {@link Addon}, because the element is in the
     * {@code client} source set.
     *
     * @param roundEnv the environment of the current round
     */
    private void refuseClientElements(RoundEnvironment roundEnv) {
        for (var annotation : ANNOTATIONS) {
            var label = "@" + annotation.getCanonicalName().substring(Addon.class.getPackageName().length() + 1);
            for (var element : roundEnv.getElementsAnnotatedWith(annotation)) {
                var kind = element instanceof ExecutableElement ? " method " : " class ";
                this.error(label + kind + AddonValidator.qualifiedName(element) + " is in the client source set. It must be in main.", element);
            }
        }
    }

    /**
     * Reports an error for each {@link Addon.Client} method of the round that is not a static, no-argument
     * {@code void} method, and an error on each of them if the round has more than one.
     *
     * @param roundEnv the environment of the current round
     */
    private void checkClientMethods(RoundEnvironment roundEnv) {
        var methods = new ArrayList<ExecutableElement>();
        for (var element : roundEnv.getElementsAnnotatedWith(Addon.Client.class)) {
            var method = (ExecutableElement) element;
            if (!AddonValidator.isStaticVoidMethod(method)) {
                this.error("client must be a static ()V method", method);
            }

            methods.add(method);
        }

        if (methods.size() > 1) {
            var names = methods.stream().map(AddonValidator::qualifiedName).sorted().collect(Collectors.joining(", "));
            for (var method : methods) {
                this.error("an addon has at most one @Addon.Client method, but this compilation has " + methods.size() + ": " + names, method);
            }
        }
    }

    /**
     * Reports an error if the method is not a static, no-argument {@code void} method, or is not in an {@link Addon}
     * class.
     *
     * @param method the annotated method
     * @param name the name of the method kind in the messages
     */
    private void checkVoidMethod(ExecutableElement method, String name) {
        if (!AddonValidator.isStaticVoidMethod(method)) {
            this.error(name + " must be a static ()V method", method);
        }

        this.checkInAddonClass(method, name);
    }

    /**
     * Checks if the method is static, takes no parameters and returns {@code void}.
     *
     * @param method the method
     * @return {@code true} if the method is a static {@code ()V} method
     */
    private static boolean isStaticVoidMethod(ExecutableElement method) {
        return method.getModifiers().contains(Modifier.STATIC) && method.getParameters().isEmpty() && method.getReturnType().getKind() == TypeKind.VOID;
    }

    /**
     * Reports an error if the method is not declared in an {@link Addon} class.
     *
     * @param method the annotated method
     * @param name the name of the method kind in the message
     */
    private void checkInAddonClass(ExecutableElement method, String name) {
        if (method.getEnclosingElement().getAnnotation(Addon.class) == null) {
            this.error(name + " must be declared in an @Addon class", method);
        }
    }

    /**
     * Reports an error if the {@link Addon.Restore} parameter type of the class is not the {@link Addon.Persist}
     * return type. It does nothing if the class does not have exactly one of each, or if a type is not valid.
     *
     * @param addon the {@link Addon} class
     */
    private void checkStateTypesMatch(Element addon) {
        ExecutableElement persist = null;
        ExecutableElement restore = null;
        for (var member : addon.getEnclosedElements()) {
            if (member instanceof ExecutableElement method) {
                if (method.getAnnotation(Addon.Persist.class) != null) {
                    persist = method;
                }

                if (method.getAnnotation(Addon.Restore.class) != null) {
                    restore = method;
                }
            }
        }

        if (persist == null || restore == null || restore.getParameters().size() != 1) {
            return;
        }

        var saved = AddonValidator.typeName(persist.getReturnType());
        var received = AddonValidator.typeName(restore.getParameters().getFirst().asType());
        if (AddonValidator.isStateType(persist.getReturnType()) && AddonValidator.isStateType(restore.getParameters().getFirst().asType()) && !saved.equals(received)) {
            this.error("restore must take the type that persist returns (" + saved + ")", restore);
        }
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
     * Gets the name of a class or a method for a message.
     *
     * @param element the class or the method
     * @return the qualified name of a class, or the qualified name of the class of a method, a dot and the name of the
     *     method
     */
    private static String qualifiedName(Element element) {
        if (element instanceof TypeElement type) {
            return type.getQualifiedName().toString();
        }
        return AddonValidator.qualifiedName(element.getEnclosingElement()) + "." + element.getSimpleName();
    }

    /**
     * Counts the members of the class that have the annotation.
     *
     * @param element the class
     * @param annotation the annotation to look for
     * @return the number of annotated members
     */
    private static int count(Element element, Class<? extends Annotation> annotation) {
        var count = 0;
        for (var member : element.getEnclosedElements()) {
            if (member.getAnnotation(annotation) != null) {
                count++;
            }
        }
        return count;
    }

    /**
     * Checks if the type can carry the state of an addon across a reload.
     *
     * @param type the type to check
     * @return {@code true} if the type is {@value #COMPOUND_TAG} or {@value #JSON_ELEMENT}
     */
    private static boolean isStateType(TypeMirror type) {
        var name = AddonValidator.typeName(type);
        return name.equals(COMPOUND_TAG) || name.equals(JSON_ELEMENT);
    }

    /**
     * Gets the name of a type without its type annotations.
     *
     * @param type the type
     * @return the qualified name of a declared type, or the text of another type
     */
    private static String typeName(TypeMirror type) {
        if (type.getKind() == TypeKind.DECLARED) {
            var element = (TypeElement) ((DeclaredType) type).asElement();
            return element.getQualifiedName().toString();
        }
        return type.toString();
    }
}
