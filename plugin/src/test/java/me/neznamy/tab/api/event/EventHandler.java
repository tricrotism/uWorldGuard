package me.neznamy.tab.api.event;

/**
 * Stand-in with the signatures uWorldGuard calls by name. Not TAB's code.
 */
public interface EventHandler<E> {

    void handle(E event);
}
