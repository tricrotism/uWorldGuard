package com.tricrotism.uworldguard.commands.framework;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Makes a method a command. The value is its route: the root label and its aliases, then literals,
 * {@code <required>} and {@code [optional]} arguments, separated by spaces. A literal's aliases are
 * joined with {@code |}, as in {@code "uwg|rg info|i [id]"}. Repeat the annotation to give one
 * method several routes.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(Command.Container.class)
public @interface Command {

    String value();

    /**
     * Holds a method's repeated {@link Command} annotations.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD) @interface Container {
        Command[] value();
    }
}
