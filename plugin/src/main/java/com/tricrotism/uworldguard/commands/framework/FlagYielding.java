package com.tricrotism.uworldguard.commands.framework;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes a {@code String} argument take the rest of the line up to the first of the command's own
 * flags, so {@code "Keep out -w arena"} gives {@code "Keep out"} and leaves {@code -w arena} to the
 * flag. A word that is not one of the command's flags, such as {@code -5}, stays in the value. It
 * implies {@link Greedy} and has to be the last argument of its route.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface FlagYielding {
}
