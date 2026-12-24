package de.waterdu.atlantis.ui.api.page;

import java.util.Set;
import java.util.regex.Pattern;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedSourceVersion;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;

/**
 * Checks {@link PageKey} classes at compile time.
 */
@SupportedAnnotationTypes("de.waterdu.atlantis.ui.api.page.PageKey")
@SupportedSourceVersion(SourceVersion.RELEASE_21)
public final class PageKeyValidator extends AbstractProcessor {

    private static final String PAGE = "de.waterdu.atlantis.ui.api.page.Page";
    private static final Pattern KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    /**
     * Creates the annotation processor.
     */
    public PageKeyValidator() {
        super();
    }

    /**
     * Reports an error for each annotated type that is not a concrete class that implements {@link Page}, or that has
     * a key that is not a resource location with a namespace.
     *
     * @param annotations the annotation types of this round
     * @param roundEnv the environment of this round
     * @return {@code true}, to claim the annotation
     */
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        var messager = this.processingEnv.getMessager();
        var types = this.processingEnv.getTypeUtils();
        var page = this.processingEnv.getElementUtils().getTypeElement(PAGE);
        for (var element : roundEnv.getElementsAnnotatedWith(PageKey.class)) {
            if (element.getKind() != ElementKind.CLASS && element.getKind() != ElementKind.RECORD || element.getModifiers().contains(Modifier.ABSTRACT)) {
                messager.printMessage(Diagnostic.Kind.ERROR, "page key must be on a concrete class", element);
            } else if (page != null && !types.isAssignable(types.erasure(element.asType()), types.erasure(page.asType()))) {
                messager.printMessage(Diagnostic.Kind.ERROR, "page key must be on a class that implements " + PAGE, element);
            }

            if (!KEY.matcher(element.getAnnotation(PageKey.class).value()).matches()) {
                messager.printMessage(Diagnostic.Kind.ERROR, "page key must be a resource location with a namespace, for example atlantis:test", element);
            }
        }
        return true;
    }
}
