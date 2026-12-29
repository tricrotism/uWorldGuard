package me.neznamy.tab.shared.features.nametags;

/**
 * Stand-in for the class inside TAB that uWorldGuard reads by name. Not TAB's code.
 */
public final class NameTagPlayerData {

    public boolean condition;
    public boolean paused;

    public boolean isDisabled() {
        return condition || paused;
    }
}
