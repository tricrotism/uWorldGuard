package com.tricrotism.uworldguard.commands.framework;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds a parameter to the {@code <name>} or {@code [name]} argument of the route. The parameter is
 * a {@code String}, {@code int} or {@code boolean}, and an optional argument that was left out
 * arrives as {@code null}, so it needs a reference type.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface Argument {

    String value();

    /**
     * The {@link Suggestions} provider for this argument, or empty for none.
     */
    String suggestions() default "";
}
