// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Sage Kummer
// Clean-room reimplementation of the public WorldGuard 7 API for interoperability.
// Not derived from WorldGuard source code.

package com.sk89q.worldguard.domains;

import com.sk89q.worldguard.util.ChangeTracked;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

/**
 * A region's owner or member list: players by UUID plus permission groups.
 *
 * <p>Wraps a uWorldGuard {@code com.tricrotism.uworldguard.domain.DefaultDomain} in place — there is
 * no domain-swap setter on an engine region, so {@link #setPlayerDomain} and {@link #setGroupDomain}
 * replace the contents rather than the object. When the domain belongs to a region, every edit that
 * changes it marks that region's world dirty.
 *
 * <p>The engine stores no names. Name-keyed reads resolve from the server's player cache and omit
 * anything unresolvable; name-keyed writes that cannot resolve are dropped with a one-time warning.
 */
public class DefaultDomain implements Domain, ChangeTracked {

    static final Runnable NO_CHANGE = () -> {};

    private final com.tricrotism.uworldguard.domain.DefaultDomain backing;
    private final Runnable onChange;
    private final PlayerDomain playerDomain;
    private final GroupDomain groupDomain;
    private boolean dirty = true;

    public DefaultDomain() {
        this(new com.tricrotism.uworldguard.domain.DefaultDomain(), NO_CHANGE);
    }

    public DefaultDomain(final DefaultDomain existing) {
        this();
        addAll(existing);
    }

    private DefaultDomain(final com.tricrotism.uworldguard.domain.DefaultDomain backing, final Runnable onChange) {
        this.backing = backing;
        this.onChange = onChange;
        this.playerDomain = new PlayerDomain(backing, onChange);
        this.groupDomain = new GroupDomain(backing, onChange);
    }

    /**
     * Internal: views an engine domain that belongs to a region, marking the region dirty on edit.
     */
    public static DefaultDomain uwgWrap(final com.tricrotism.uworldguard.domain.DefaultDomain backing,
                                        final Runnable onChange) {
        return new DefaultDomain(backing, onChange);
    }

    /**
     * Internal: the engine domain this view mutates.
     */
    public com.tricrotism.uworldguard.domain.DefaultDomain uwgBacking() {
        return backing;
    }

    public PlayerDomain getPlayerDomain() {
        return playerDomain;
    }

    public GroupDomain getGroupDomain() {
        return groupDomain;
    }

    /**
     * Replaces the players in this domain with those of {@code playerDomain}. The engine domain
     * object itself is never swapped.
     *
     * <p>The incoming ids are a snapshot and only the difference is applied. WorldGuard swaps a
     * reference here, so handing back the domain's own {@code PlayerDomain} costs nothing there, and
     * that is the natural way to write back after editing one. Here it changes nothing and marks
     * nothing, and a player in both domains is never missing in between.
     */
    public void setPlayerDomain(final PlayerDomain playerDomain) {
        if (replacePlayers(playerDomain.getUniqueIds())) {
            changed();
        }
    }

    /**
     * Replaces the groups in this domain with those of {@code groupDomain}, the way
     * {@link #setPlayerDomain} replaces players.
     */
    public void setGroupDomain(final GroupDomain groupDomain) {
        if (replaceGroups(Set.copyOf(groupDomain.getGroups()))) {
            changed();
        }
    }

    /**
     * Internal: replaces this domain's players and groups with those of {@code other}, which may be
     * this domain itself. Both are read before anything changes, and a change is marked once.
     */
    public void uwgReplace(final DefaultDomain other) {
        final Set<UUID> players = other.getUniqueIds();
        final Set<String> groups = Set.copyOf(other.getGroups());
        final boolean playersChanged = replacePlayers(players);
        final boolean groupsChanged = replaceGroups(groups);
        if (playersChanged || groupsChanged) {
            changed();
        }
    }

    public Set<UUID> getUniqueIds() {
        return backing.getPlayers();
    }

    public Set<String> getGroups() {
        return backing.getGroups();
    }

    /**
     * Names for the players in this domain, resolved from the server's player cache. Players the
     * server has never seen are omitted.
     */
    public Set<String> getPlayers() {
        return resolveNames(backing.getPlayers());
    }

    public void addPlayer(final UUID uniqueId) {
        if (backing.containsPlayer(uniqueId)) {
            return;
        }
        backing.addPlayer(uniqueId);
        changed();
    }

    /**
     * Adds a player by name, resolved from the server's player cache. An unresolvable name is dropped
     * and warned about once.
     */
    public void addPlayer(final String name) {
        final UUID uniqueId = com.tricrotism.uworldguard.wgcompat.NameResolver.uuid(name);
        if (uniqueId == null) {
            com.tricrotism.uworldguard.wgcompat.NameResolver.warnUnresolved("DefaultDomain.addPlayer(String)", name);
            com.tricrotism.uworldguard.wgcompat.CompatDiagnostics.stub("DefaultDomain.addPlayer(String)");
            return;
        }
        addPlayer(uniqueId);
    }

    public void addGroup(final String name) {
        if (backing.containsGroup(name)) {
            return;
        }
        backing.addGroup(name);
        changed();
    }

    public void removePlayer(final UUID uuid) {
        if (!backing.containsPlayer(uuid)) {
            return;
        }
        backing.removePlayer(uuid);
        changed();
    }

    public void removePlayer(final String name) {
        final UUID uniqueId = com.tricrotism.uworldguard.wgcompat.NameResolver.uuid(name);
        if (uniqueId != null) {
            removePlayer(uniqueId);
        }
    }

    public void removeGroup(final String name) {
        if (!backing.containsGroup(name)) {
            return;
        }
        backing.removeGroup(name);
        changed();
    }

    public void addAll(final DefaultDomain other) {
        boolean edited = backing.addPlayers(other.getUniqueIds());
        for (final String group : other.getGroups()) {
            if (!backing.containsGroup(group)) {
                backing.addGroup(group);
                edited = true;
            }
        }
        if (edited) {
            changed();
        }
    }

    public void removeAll(final DefaultDomain other) {
        boolean edited = false;
        for (final UUID uniqueId : other.getUniqueIds()) {
            if (backing.containsPlayer(uniqueId)) {
                backing.removePlayer(uniqueId);
                edited = true;
            }
        }
        for (final String group : other.getGroups()) {
            if (backing.containsGroup(group)) {
                backing.removeGroup(group);
                edited = true;
            }
        }
        if (edited) {
            changed();
        }
    }

    public void removeAll() {
        clear();
    }

    @Override
    public void clear() {
        if (backing.isEmpty()) {
            return;
        }
        for (final UUID uniqueId : backing.getPlayers()) {
            backing.removePlayer(uniqueId);
        }
        for (final String group : backing.getGroups()) {
            backing.removeGroup(group);
        }
        changed();
    }

    @Override
    public boolean contains(final UUID uniqueId) {
        return backing.containsPlayer(uniqueId);
    }

    /**
     * The one membership test that can answer for groups, because it is the one holding a player to
     * ask. {@link #contains(UUID)} and the name form cannot: a uuid has no permissions attached to
     * it, so both stay player-only, as they are in WorldGuard.
     */
    @Override
    public boolean contains(final com.sk89q.worldguard.LocalPlayer player) {
        return playerDomain.contains(player) || groupDomain.contains(player);
    }

    public void addPlayer(final com.sk89q.worldguard.LocalPlayer player) {
        addPlayer(player.getUniqueId());
    }

    public void removePlayer(final com.sk89q.worldguard.LocalPlayer player) {
        removePlayer(player.getUniqueId());
    }

    @Override
    @Deprecated
    public boolean contains(final String playerName) {
        final UUID uniqueId = com.tricrotism.uworldguard.wgcompat.NameResolver.uuid(playerName);
        return uniqueId != null && backing.containsPlayer(uniqueId);
    }

    @Override
    public int size() {
        return backing.size();
    }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    @Override
    public void setDirty(final boolean dirty) {
        this.dirty = dirty;
    }

    public String toGroupsString() {
        return join(backing.getGroups(), "*");
    }

    /**
     * The players in this domain by name, comma separated. Players the server has never seen are
     * omitted, because the engine has no name to print for them.
     */
    public String toPlayersString() {
        return join(getPlayers(), "");
    }

    /**
     * As {@link #toPlayersString()}, but a player missing from the server's cache is printed from
     * {@code cache} when it has them, and as their UUID otherwise.
     */
    public String toPlayersString(final com.sk89q.worldguard.util.profile.cache.ProfileCache cache) {
        final Set<String> names = new LinkedHashSet<>(backing.size());
        for (final UUID uniqueId : backing.getPlayers()) {
            String name = com.tricrotism.uworldguard.wgcompat.NameResolver.name(uniqueId);
            if (name == null && cache != null) {
                final com.sk89q.worldguard.util.profile.Profile profile = cache.getIfPresent(uniqueId);
                name = profile == null ? null : profile.getName();
            }
            names.add(name == null ? "uuid:" + uniqueId : name);
        }
        return join(names, "");
    }

    public String toUserFriendlyString() {
        return friendly(toPlayersString());
    }

    /**
     * @see #toPlayersString(com.sk89q.worldguard.util.profile.cache.ProfileCache)
     */
    public String toUserFriendlyString(final com.sk89q.worldguard.util.profile.cache.ProfileCache cache) {
        return friendly(toPlayersString(cache));
    }

    private String friendly(final String players) {
        final String groups = toGroupsString();
        if (players.isEmpty()) {
            return groups;
        }
        return groups.isEmpty() ? players : players + "; " + groups;
    }

    @Override
    public String toString() {
        return "DefaultDomain{players=" + backing.getPlayers() + ", groups=" + backing.getGroups() + '}';
    }

    static Set<String> resolveNames(final Set<UUID> uniqueIds) {
        final Set<String> names = new LinkedHashSet<>(uniqueIds.size());
        for (final UUID uniqueId : uniqueIds) {
            final String name = com.tricrotism.uworldguard.wgcompat.NameResolver.name(uniqueId);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    private static String join(final Set<String> values, final String prefix) {
        final StringJoiner joiner = new StringJoiner(", ");
        for (final String value : values) {
            joiner.add(prefix + value);
        }
        return joiner.toString();
    }

    /**
     * Removes the players missing from {@code incoming}, then adds the new ones. Returns whether the
     * engine domain changed.
     */
    private boolean replacePlayers(final Set<UUID> incoming) {
        boolean edited = false;
        for (final UUID uniqueId : backing.getPlayers()) {
            if (!incoming.contains(uniqueId)) {
                backing.removePlayer(uniqueId);
                edited = true;
            }
        }
        return backing.addPlayers(incoming) || edited;
    }

    /**
     * {@link #replacePlayers} for groups.
     */
    private boolean replaceGroups(final Set<String> incoming) {
        boolean edited = false;
        for (final String group : backing.getGroups()) {
            if (!incoming.contains(group)) {
                backing.removeGroup(group);
                edited = true;
            }
        }
        for (final String group : incoming) {
            if (!backing.containsGroup(group)) {
                backing.addGroup(group);
                edited = true;
            }
        }
        return edited;
    }

    private void changed() {
        dirty = true;
        onChange.run();
    }
}
