package de.waterdu.atlantis.network;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Gives an {@link AddonMessage} a name of its own. Without it, the name is the record name in snake case. Use it to
 * keep the ID of a message when the record gets a new name.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface MessageId {

    /**
     * @return the name part of the message ID, a valid resource location path such as {@code points/set}
     */
    String value();
}
