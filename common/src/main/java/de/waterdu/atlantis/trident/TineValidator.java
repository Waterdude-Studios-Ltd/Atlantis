package de.waterdu.atlantis.trident;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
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
import java.lang.annotation.Annotation;
import java.util.Set;

/**
 * Checks {@link Tine} classes and the methods that Trident calls on them at compile time:
 * <ul>
 *     <li>{@link Tine.Barb} and {@link Tine.Unbarb} must be static, no-argument {@code void} methods;</li>
 *     <li>{@link Tine.Persist} must be a static, no-argument method that returns a {@value #COMPOUND_TAG} or a
 *     {@value #JSON_ELEMENT};</li>
 *     <li>{@link Tine.Restore} must be a static method with one {@value #COMPOUND_TAG} or {@value #JSON_ELEMENT}
 *     parameter, of the type that {@link Tine.Persist} returns if the class has both.</li>
 * </ul>
 * All of these must be declared in a {@link Tine} class, and a {@link Tine} class must have at most one method with
 * each annotation.
 */
@SupportedAnnotationTypes({
        "de.waterdu.atlantis.trident.Tine",
        "de.waterdu.atlantis.trident.Tine.Barb",
        "de.waterdu.atlantis.trident.Tine.Unbarb",
        "de.waterdu.atlantis.trident.Tine.Persist",
        "de.waterdu.atlantis.trident.Tine.Restore"
})
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public final class TineValidator extends AbstractProcessor {

    private static final String COMPOUND_TAG = "net.minecraft.nbt.CompoundTag";
    private static final String JSON_ELEMENT = "com.google.gson.JsonElement";

    /**
     * Creates the processor.
     */
    public TineValidator() {
        super();
    }

    /**
     * Reports an error for each annotated method that is not valid and for each {@link Tine} class with more than
     * one method with the same annotation. It reports a warning for each {@link Tine} class with no barb.
     *
     * @param annotations the annotation types to process
     * @param roundEnv the environment of the current round
     * @return {@code true} always, so that no other processor claims the annotations
     */
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        for (var element : roundEnv.getElementsAnnotatedWith(Tine.Barb.class)) {
            this.checkVoidMethod((ExecutableElement) element, "barb");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Tine.Unbarb.class)) {
            this.checkVoidMethod((ExecutableElement) element, "unbarb");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Tine.Persist.class)) {
            var method = (ExecutableElement) element;
            if (!method.getModifiers().contains(Modifier.STATIC) || !method.getParameters().isEmpty() || !TineValidator.isStateType(method.getReturnType())) {
                this.error("persist must be a static method with no parameters that returns " + COMPOUND_TAG + " or " + JSON_ELEMENT, method);
            }

            this.checkInTineClass(method, "persist");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Tine.Restore.class)) {
            var method = (ExecutableElement) element;
            if (!method.getModifiers().contains(Modifier.STATIC) || method.getParameters().size() != 1 || !TineValidator.isStateType(method.getParameters().getFirst().asType())) {
                this.error("restore must be a static method with one " + COMPOUND_TAG + " or " + JSON_ELEMENT + " parameter", method);
            }

            this.checkInTineClass(method, "restore");
        }

        for (var element : roundEnv.getElementsAnnotatedWith(Tine.class)) {
            var barbs = TineValidator.count(element, Tine.Barb.class);
            if (barbs == 0) {
                this.processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "tine class has no @Tine.Barb method", element);
            } else if (barbs > 1) {
                this.error("tine class has more than one @Tine.Barb method", element);
            }

            if (TineValidator.count(element, Tine.Unbarb.class) > 1) {
                this.error("tine class has more than one @Tine.Unbarb method", element);
            }

            if (TineValidator.count(element, Tine.Persist.class) > 1) {
                this.error("tine class has more than one @Tine.Persist method", element);
            }

            if (TineValidator.count(element, Tine.Restore.class) > 1) {
                this.error("tine class has more than one @Tine.Restore method", element);
            }

            this.checkStateTypesMatch(element);
        }

        return true;
    }

    /**
     * Reports an error if the method is not a static, no-argument {@code void} method, or is not in a {@link Tine}
     * class.
     *
     * @param method the annotated method
     * @param name the name of the method kind in the messages
     */
    private void checkVoidMethod(ExecutableElement method, String name) {
        if (!method.getModifiers().contains(Modifier.STATIC) || !method.getParameters().isEmpty() || method.getReturnType().getKind() != TypeKind.VOID) {
            this.error(name + " must be a static ()V method", method);
        }

        this.checkInTineClass(method, name);
    }

    /**
     * Reports an error if the method is not declared in a {@link Tine} class.
     *
     * @param method the annotated method
     * @param name the name of the method kind in the message
     */
    private void checkInTineClass(ExecutableElement method, String name) {
        if (method.getEnclosingElement().getAnnotation(Tine.class) == null) {
            this.error(name + " must be declared in a @Tine class", method);
        }
    }

    /**
     * Reports an error if the {@link Tine.Restore} parameter type of the class is not the {@link Tine.Persist}
     * return type. It does nothing if the class does not have exactly one of each, or if a type is not valid.
     *
     * @param tine the {@link Tine} class
     */
    private void checkStateTypesMatch(Element tine) {
        ExecutableElement persist = null;
        ExecutableElement restore = null;
        for (var member : tine.getEnclosedElements()) {
            if (member instanceof ExecutableElement method) {
                if (method.getAnnotation(Tine.Persist.class) != null) {
                    persist = method;
                }

                if (method.getAnnotation(Tine.Restore.class) != null) {
                    restore = method;
                }
            }
        }

        if (persist == null || restore == null || restore.getParameters().size() != 1) {
            return;
        }

        var saved = TineValidator.typeName(persist.getReturnType());
        var received = TineValidator.typeName(restore.getParameters().getFirst().asType());
        if (TineValidator.isStateType(persist.getReturnType()) && TineValidator.isStateType(restore.getParameters().getFirst().asType()) && !saved.equals(received)) {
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
     * Checks if the type can carry the state of a Tine across a reload.
     *
     * @param type the type to check
     * @return {@code true} if the type is {@value #COMPOUND_TAG} or {@value #JSON_ELEMENT}
     */
    private static boolean isStateType(TypeMirror type) {
        var name = TineValidator.typeName(type);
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
