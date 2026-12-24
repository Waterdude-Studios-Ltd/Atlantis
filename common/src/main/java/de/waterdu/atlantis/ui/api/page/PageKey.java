package de.waterdu.atlantis.ui.api.page;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Gives a {@link Page} class the key that identifies it in the {@link PageRegistry}. The Bootstrapper finds the
 * annotated classes of mods and addons at init, so no instance of the page is necessary. The annotation is not
 * inherited, because decorations apply to the exact class of a page.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface PageKey {

    /**
     * Gets the key of the page.
     *
     * @return a resource location with a namespace, for example {@code atlantis:test}
     */
    String value();
}
