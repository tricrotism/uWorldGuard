package me.neznamy.tab.api.nametag;

import me.neznamy.tab.api.TabPlayer;

/**
 * Stand-in with the signatures uWorldGuard calls by name. Not TAB's code.
 */
public interface NameTagManager {

    void setCollisionRule(TabPlayer player, Boolean collision);

    boolean hasTeamHandlingPaused(TabPlayer player);

    void pauseTeamHandling(TabPlayer player);

    void resumeTeamHandling(TabPlayer player);
}
