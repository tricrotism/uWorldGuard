package me.neznamy.tab.api;

import me.neznamy.tab.api.event.EventBus;
import me.neznamy.tab.api.nametag.NameTagManager;

/**
 * Stand-in with the signatures uWorldGuard calls by name. Not TAB's code.
 */
public abstract class TabAPI {

    public static TabAPI instance;

    public static TabAPI getInstance() {
        if (instance == null) {
            throw new IllegalStateException("not loaded");
        }
        return instance;
    }

    public abstract TabPlayer getPlayer(String name);

    public abstract NameTagManager getNameTagManager();

    public abstract EventBus getEventBus();
}
