package com.tricrotism.uworldguard.commands.framework;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names a suggestion provider that {@link Argument#suggestions()} and
 * {@link CommandFlag#suggestions()} refer to. The method takes a {@link SuggestionContext} and the
 * text typed so far for that argument, and returns {@code List<String>}. For a greedy argument the
 * text is everything typed after the argument starts, and each suggestion replaces all of it.
 * Suggestions that do not start with the typed text are dropped, ignoring case.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Suggestions {

    String value();
}
