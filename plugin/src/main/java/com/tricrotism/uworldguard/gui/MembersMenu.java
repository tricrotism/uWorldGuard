package com.tricrotism.uworldguard.gui;

import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.event.RegionMembershipChangeEvent;
import com.tricrotism.uworldguard.region.EditResult;
import com.tricrotism.uworldguard.region.ProtectedRegion;
import com.tricrotism.uworldguard.region.RegionEditorImpl;
import com.tricrotism.uworldguard.region.RegionManager;
import com.tricrotism.uworldguard.text.Messages;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import xyz.xenondevs.invui.gui.Markers;
import xyz.xenondevs.invui.gui.PagedGui;
import xyz.xenondevs.invui.item.Item;
import xyz.xenondevs.invui.item.ItemBuilder;
import xyz.xenondevs.invui.window.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * InvUI owner/member editor for a region. Players are listed as heads and permission groups as name
 * tags; clicking one twice removes it. The two add buttons prompt for a player, or a group as
 * {@code g:name}, in chat. Domain edits are thread-safe.
 */
@NullMarked
public final class MembersMenu {

    private final Plugin plugin;
    private final World world;
    private final RegionManager manager;
    private final ProtectedRegion region;
    private final String regionId;
    private final ChatInputService chatInput;
    private final Consumer<Player> back;
    private @Nullable PagedGui<Item> gui;

    /**
     * @param back reopens the region page this menu was reached from
     */
    public MembersMenu(final Plugin plugin, final World world, final RegionManager manager,
                       final ProtectedRegion region, final ChatInputService chatInput, final Consumer<Player> back) {
        this.plugin = plugin;
        this.world = world;
        this.manager = manager;
        this.region = region;
        this.regionId = region.getId();
        this.chatInput = chatInput;
        this.back = back;
    }

    public void open(final Player player) {
        final PagedGui<Item> built = PagedGui.itemsBuilder()
            .setStructure(
                "x x x x x x x x x",
                "x x x x x x x x x",
                "x x x x x x x x x",
                "x x x x x x x x x",
                "x x x x x x x x x",
                "< B . O . M . C >")
            .addIngredient('x', Markers.CONTENT_LIST_SLOT_HORIZONTAL)
            .addIngredient('<', new PageButtons.Previous())
            .addIngredient('>', new PageButtons.Next())
            .addIngredient('B', MenuItems.back("region", back))
            .addIngredient('O', addItem(true))
            .addIngredient('M', addItem(false))
            .addIngredient('C', MenuItems.close())
            .setContent(entries())
            .build();
        this.gui = built;

        Window.builder()
            .setViewer(player)
            .setTitle(Messages.format("<dark_gray>Members: <aqua><id>",
                Placeholder.unparsed("id", region.getId())))
            .setUpperGui(built)
            .build()
            .open();
    }

    private List<Item> entries() {
        final List<Item> items = new ArrayList<>();
        addEntries(items, region.getOwners(), true);
        addEntries(items, region.getMembers(), false);
        return items;
    }

    private void addEntries(final List<Item> items, final DefaultDomain domain, final boolean owner) {
        for (final String group : domain.getGroups()) {
            items.add(entry(Material.NAME_TAG, "g:" + group, owner, (editor, clicker) ->
                editor.setGroupTrusted(region, role(owner), group, false, clicker)));
        }
        for (final UUID uuid : domain.getPlayers()) {
            items.add(entry(Material.PLAYER_HEAD, nameOf(uuid), owner, (editor, clicker) ->
                editor.removePlayer(region, role(owner), uuid, clicker)));
        }
    }

    private Item entry(
        final Material icon, final String name, final boolean owner,
        final BiFunction<RegionEditorImpl, Player, EditResult> remove
    ) {
        return MenuItems.confirm(icon,
            Messages.format("<!i><yellow><name>", Placeholder.unparsed("name", name)),
            List.of(
                Messages.format(owner
                    ? "<!i><gray>Owner <dark_gray>(can build and manage the region)"
                    : "<!i><gray>Member <dark_gray>(can build in the region)"),
                Messages.format("<!i><dark_gray>Click twice to remove")),
            clicker -> {
                if (MenuItems.denied(clicker, MenuItems.MEMBERS, world, manager)) {
                    return;
                }
                if (remove.apply(new RegionEditorImpl(world, manager), clicker) == EditResult.NOT_FOUND) {
                    clicker.sendMessage(Messages.format("<red>Region <aqua><id></aqua> no longer exists.",
                        Placeholder.unparsed("id", regionId)));
                    return;
                }
                if (gui != null) {
                    gui.setContent(entries());
                }
            });
    }

    private Item addItem(final boolean owner) {
        return Item.builder()
            .setItemProvider(new ItemBuilder(owner ? Material.GOLDEN_HELMET : Material.LEATHER_HELMET)
                .setName(Messages.format(owner ? "<!i><green>Add owner" : "<!i><green>Add member"))
                .addLoreLines(
                    Messages.format(owner
                        ? "<!i><gray>Owners can build and manage the region"
                        : "<!i><gray>Members can build in the region"),
                    Messages.format("<!i><dark_gray>Click, then type a player name or g:group")))
            .addClickHandler(MenuItems.once((item, click) -> promptAdd(click.player(), owner)))
            .build();
    }

    private static RegionMembershipChangeEvent.Role role(final boolean owner) {
        return owner ? RegionMembershipChangeEvent.Role.OWNER : RegionMembershipChangeEvent.Role.MEMBER;
    }

    void promptAdd(final Player player, final boolean owner) {
        if (MenuItems.denied(player, MenuItems.MEMBERS, world, manager)) {
            return;
        }
        MenuItems.prompt(player, chatInput,
            Messages.format((owner ? "<gray>Type the name of the player to add as an owner"
                : "<gray>Type the name of the player to add as a member")
                + ", or <white>g:name</white> for a permission group."),
            null, name -> {
            if (MenuItems.denied(player, MenuItems.MEMBERS, world, manager)) {
                return;
            }
            final String group = RegionEditorImpl.groupName(name.trim());
            if (group != null) {
                addGroup(player, group, owner);
                return;
            }
            Bukkit.getAsyncScheduler().runNow(plugin, task -> {
                final OfflinePlayer target = Bukkit.getOfflinePlayer(name);
                if (!target.isOnline() && !target.hasPlayedBefore()) {
                    player.sendMessage(Messages.format("<red>No player named <aqua><player></aqua> "
                        + "has played here.", Placeholder.unparsed("player", name)));
                    player.getScheduler().run(plugin, t -> open(player), null);
                    return;
                }
                if (MenuItems.outdated(player, world, manager)) {
                    return;
                }
                final EditResult result = new RegionEditorImpl(world, manager)
                    .addPlayer(region, role(owner), target.getUniqueId(), player);
                if (reportAdded(player, result, name, owner)) {
                    player.getScheduler().run(plugin, t -> open(player), null);
                }
            });
            }, () -> open(player));
    }

    private void addGroup(final Player player, final String group, final boolean owner) {
        if (group.isBlank() || group.indexOf(' ') >= 0) {
            player.sendMessage(Messages.format("<red>Name one group after <aqua>g:</aqua>, for example <aqua>g:staff</aqua>."));
            open(player);
            return;
        }
        final EditResult result = new RegionEditorImpl(world, manager)
            .setGroupTrusted(region, role(owner), group, true, player);
        if (reportAdded(player, result, "g:" + group, owner)) {
            open(player);
        }
    }

    /**
     * Tells the player what came of an addition. Returns whether the region is still there to show.
     */
    private boolean reportAdded(
        final Player player, final EditResult result, final String name, final boolean owner
    ) {
        if (result == EditResult.NOT_FOUND) {
            player.sendMessage(Messages.format("<red>Region <aqua><id></aqua> no longer exists.",
                Placeholder.unparsed("id", regionId)));
            return false;
        }
        if (result == EditResult.APPLIED || result == EditResult.UNCHANGED) {
            player.sendMessage(Messages.format("<green>Added <aqua><name></aqua> as <role>.",
                Placeholder.unparsed("name", name),
                Placeholder.unparsed("role", owner ? "owner" : "member")));
        }
        return true;
    }

    /**
     * A display name for a trusted player. Online is a field read; offline is not resolved.
     *
     * <p>{@code OfflinePlayer.getName()} reads and decompresses that player's {@code .dat} off disk
     * despite looking like a getter, and this runs once per entry every time the menu is built —
     * including the rebuild after each removal click, on the thread the click arrived on. A short
     * uuid is a worse label than a name, but it is not worth blocking a tick per member to avoid.
     */
    private static String nameOf(final UUID uuid) {
        final Player online = Bukkit.getPlayer(uuid);
        return online != null ? online.getName() : uuid.toString().substring(0, 8);
    }
}
