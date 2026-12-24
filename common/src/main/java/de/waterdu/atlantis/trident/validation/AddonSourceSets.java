package de.waterdu.atlantis.trident.validation;

import de.waterdu.atlantis.util.java.ExceptionUtils;

import javax.annotation.processing.ProcessingEnvironment;

/**
 * The processor option that names the source set of an addon that javac compiles. The addon plugin passes
 * {@code -Aatlantis.sourceSet=client} to the compilation of the {@code client} source set, so that Atlantis' annotation
 * processors can refuse code that must be in {@code main}. Without the option, the processors treat the code as
 * {@code main}. The class uses no class of Minecraft, because the processor path of an addon build has none.
 */
public final class AddonSourceSets {

    /**
     * The name of the processor option.
     */
    public static final String OPTION = "atlantis.sourceSet";

    /**
     * The value of the option for the {@code client} source set.
     */
    public static final String CLIENT = "client";

    private AddonSourceSets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Tells if javac compiles the {@code client} source set of an addon.
     *
     * @param environment the environment of the processor
     * @return {@code true} if the option is {@value #CLIENT}
     */
    public static boolean isClient(ProcessingEnvironment environment) {
        return CLIENT.equals(environment.getOptions().get(OPTION));
    }
}
