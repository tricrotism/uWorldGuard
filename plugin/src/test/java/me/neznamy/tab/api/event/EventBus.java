package me.neznamy.tab.api.event;

/**
 * Stand-in with the signatures uWorldGuard calls by name. Not TAB's code.
 */
public interface EventBus {

    <E extends TabEvent> void register(Class<E> type, EventHandler<E> handler);

    <E extends TabEvent> void unregister(EventHandler<E> handler);
}
