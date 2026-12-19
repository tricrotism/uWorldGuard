package com.tricrotism.uworldguard.commands.framework;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds a parameter to a flag typed after the arguments, as {@code --name} or {@code -alias}. On a
 * {@code String} it takes the next word as its value and arrives as {@code null} when not given. On a
 * {@code boolean} it takes no value and is {@code true} when present.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface CommandFlag {

    String value();

    /**
     * Short spellings, each typed with a single dash.
     */
    String[] aliases() default {};

    /**
     * The {@link Suggestions} provider for the flag's value, or empty for none.
     */
    String suggestions() default "";
}
