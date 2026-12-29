package com.tricrotism.uworldguard.commands;

import com.tricrotism.uworldguard.UWorldGuard;
import com.tricrotism.uworldguard.commands.framework.Argument;
import com.tricrotism.uworldguard.commands.framework.Command;
import com.tricrotism.uworldguard.commands.framework.CommandDescription;
import com.tricrotism.uworldguard.commands.framework.CommandFlag;
import com.tricrotism.uworldguard.commands.framework.CommandTree;
import com.tricrotism.uworldguard.commands.framework.FlagYielding;
import com.tricrotism.uworldguard.commands.framework.Greedy;
import com.tricrotism.uworldguard.commands.framework.Permission;
import com.tricrotism.uworldguard.commands.framework.SuggestionContext;
import com.tricrotism.uworldguard.commands.framework.Suggestions;
import com.tricrotism.uworldguard.config.Bypass;
import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.event.RegionMembershipChangeEvent;
import com.tricrotism.uworldguard.flags.*;
import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.gui.*;
import com.tricrotism.uworldguard.listeners.SettingNotice;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.selection.Selection;
import com.tricrotism.uworldguard.selection.SelectionService;
import com.tricrotism.uworldguard.text.DenyDebug;
import com.tricrotism.uworldguard.text.MessageService;
import com.tricrotism.uworldguard.text.Messages;
import com.tricrotism.uworldguard.util.BlockVector3;
import com.tricrotism.uworldguard.util.Locations;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;
import java.util.logging.Level;

/**
 * Region management commands, registered through {@link CommandTree}.
 */
@NullMarked
public final class RegionCommands {

    private final UWorldGuard plugin;
    private final RegionContainerImpl container;
    private final SelectionService selection;
    private final ChatInputService chatInput;
    private final MessageService messages;
    private @Nullable CommandTree tree;

    public RegionCommands(
        final UWorldGuard plugin, final RegionContainerImpl container, final SelectionService selection,
        final ChatInputService chatInput, final MessageService messages
    ) {
        this.plugin = plugin;
        this.container = container;
        this.selection = selection;
        this.chatInput = chatInput;
        this.messages = messages;
    }

    /**
     * Builds the command tree from this and {@code extraHandlers}, and registers it with Paper each
     * time the server builds its commands. A failure while registering is logged, not thrown: Paper
     * runs the first registration while the server starts, and an exception there stops the server.
     *
     * @throws IllegalStateException when the annotations do not describe a usable tree
     */
    public void register(final Object... extraHandlers) {
        final Object[] handlers = new Object[extraHandlers.length + 1];
        handlers[0] = this;
        System.arraycopy(extraHandlers, 0, handlers, 1, extraHandlers.length);
        final CommandTree built = CommandTree.of(plugin.getLogger(), handlers);
        this.tree = built;
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            try {
                built.register(event.registrar());
            } catch (final RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not register the /uwg commands", e);
            }
        });
    }

    /**
     * One section of the help output: the word a player types after {@code /uwg help}, the heading it
     * prints under, and a line saying what the section is for.
     */
    private record Section(String key, String title, String summary) {}

    private static final List<Section> SECTIONS = List.of(
        new Section("regions", "Regions", "make, reshape and remove regions"),
        new Section("inspect", "Inspecting", "see what is here and what it does"),
        new Section("flags", "Flags", "set flags, priority and inheritance"),
        new Section("people", "Owners & members", "decide who may build"),
        new Section("menus", "Menus", "click through it instead of typing"),
        new Section("admin", "Administration", "reload, import, bypass, diagnostics"),
        new Section("other", "Other", "everything else"));

    /**
     * Which section a command belongs to, keyed by its first literal. Anything not listed falls into
     * "other", so a newly added command still shows up without touching this map.
     */
    private static final Map<String, String> HELP_SECTIONS = Map.ofEntries(
        Map.entry("define", "regions"),
        Map.entry("redefine", "regions"),
        Map.entry("remove", "regions"),
        Map.entry("list", "inspect"),
        Map.entry("info", "inspect"),
        Map.entry("here", "inspect"),
        Map.entry("teleport", "inspect"),
        Map.entry("flag", "flags"),
        Map.entry("flags", "inspect"),
        Map.entry("priority", "flags"),
        Map.entry("parent", "flags"),
        Map.entry("owner", "people"),
        Map.entry("member", "people"),
        Map.entry("menu", "menus"),
        Map.entry("settings", "menus"),
        Map.entry("bypass", "admin"),
        Map.entry("debug", "admin"),
        Map.entry("reload", "admin"),
        Map.entry("migrate", "admin"),
        Map.entry("blacklist", "admin"),
        Map.entry("share", "admin"),
        Map.entry("unshare", "admin"),
        Map.entry("shared", "admin"),
        Map.entry("compat", "admin"));

    /**
     * Spellings kept working for anyone who already types them — WorldGuard's own names, and the ones
     * uWorldGuard shipped before the shapes moved behind {@code define}. They do the same thing as the
     * command that replaced them, and are left out of the help so the list stays the short one.
     */
    private static final Set<String> LEGACY_NAMES = Set.of(
        "define-cylinder", "define-sphere", "define-polygon",
        "redefine-cylinder", "redefine-sphere", "redefine-polygon",
        "addowner", "removeowner", "addmember", "removemember",
        "setparent", "removeparent", "tp");

    /**
     * The three commands worth knowing before any of the others.
     */
    private static final List<String> STARTERS = List.of("/uwg define <id>", "/uwg here", "/uwg menu");

    /**
     * Gap left between regions renumbered by {@code /uwg priority a>b}. Wide enough that slotting one
     * region between two of them afterwards is a plain number, not another reorder.
     */
    private static final int PRIORITY_STEP = 10;

    private static final String NOT_STARTED = "uWorldGuard could not start, so every world stays locked until the"
        + " server is restarted. The console says why.";

    /**
     * The longest line the client chat box accepts. A suggested command past it is cut short.
     */
    static final int CHAT_INPUT_LIMIT = 256;

    /**
     * The landing page: three commands to start with, then one clickable row per section. Printing
     * every command at once put two dozen lines of syntax on screen before a player knew which of
     * them they wanted, and the useful ones scrolled away with the rest.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg")
    @CommandDescription("Show what uWorldGuard can do")
    public void help(final CommandSender sender) {
        final Map<String, List<Component>> sections = visibleCommands(sender);
        if (sections == null) return;

        Component message = Component.text("uWorldGuard", NamedTextColor.AQUA)
            .append(Component.text("  —  click a section to see its commands", CommandText.DESCRIPTION))
            .append(Component.newline())
            .append(CommandText.header("Start here"));
        for (final String starter : STARTERS) {
            message = message.append(Component.newline()).append(Component.text("  ")).append(
                CommandText.suggestable(CommandText.syntax(starter), starter + " ",
                    "Click to put this in your chat box"));
        }

        message = message.append(Component.newline()).append(CommandText.header("Sections"));
        for (final Section section : SECTIONS) {
            final List<Component> lines = sections.get(section.key());
            if (lines == null) continue;
            message = message.append(Component.newline()).append(CommandText.runnable(
                Component.text("  " + section.title(), CommandText.LITERAL)
                    .append(Component.text(" (" + lines.size() + ")", CommandText.PUNCTUATION))
                    .append(Component.text("  " + section.summary(), CommandText.DESCRIPTION)),
                "/uwg help " + section.key(),
                "/uwg help " + section.key()));
        }

        sender.sendMessage(message.append(Component.newline()).append(CommandText.runnable(
            Component.text("  everything at once", CommandText.DESCRIPTION),
            "/uwg help all", "/uwg help all")));
    }

    /**
     * One section's commands, or every one of them for {@code all}.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg help [section]")
    @CommandDescription("Show the commands in one section, or all of them")
    public void helpSection(
        final CommandSender sender,
        @Argument(value = "section", suggestions = "help-sections") final @Nullable String name
    ) {
        if (name == null) {
            help(sender);
            return;
        }
        final Map<String, List<Component>> sections = visibleCommands(sender);
        if (sections == null) return;

        final boolean all = "all".equalsIgnoreCase(name);
        Component message = null;
        for (final Section section : SECTIONS) {
            if (!all && !section.key().equalsIgnoreCase(name)) continue;
            final List<Component> lines = sections.get(section.key());
            if (lines == null) continue;

            message = message == null ? CommandText.header(section.title())
                : message.append(Component.newline()).append(CommandText.header(section.title()));
            for (final Component line : lines) {
                message = message.append(Component.newline()).append(line);
            }
        }

        if (message == null) {
            error(sender, "No section named <aqua><name></aqua>. Run <aqua>/uwg</aqua> to see them.",
                Placeholder.unparsed("name", name));
            return;
        }
        sender.sendMessage(message.append(Component.newline()).append(
            Component.text("Colours: ", CommandText.DESCRIPTION)
                .append(Component.text("command", CommandText.LITERAL))
                .append(Component.text("  <", CommandText.PUNCTUATION))
                .append(Component.text("required", CommandText.REQUIRED))
                .append(Component.text(">  [", CommandText.PUNCTUATION))
                .append(Component.text("optional", CommandText.OPTIONAL))
                .append(Component.text("]", CommandText.PUNCTUATION))));
    }

    @Suggestions("help-sections")
    public List<String> suggestHelpSections(final SuggestionContext context, final String input) {
        final List<String> keys = new ArrayList<>(SECTIONS.size() + 1);
        for (final Section section : SECTIONS) {
            keys.add(section.key());
        }
        keys.add("all");
        return keys;
    }

    /**
     * Every command this sender may run, as rendered lines grouped by section key, with the legacy
     * spellings left out. {@code null} when the tree is not built yet.
     */
    private @Nullable Map<String, List<Component>> visibleCommands(final CommandSender sender) {
        final CommandTree built = this.tree;
        if (built == null) return null;

        final Map<String, List<Component>> sections = new HashMap<>();
        for (final CommandTree.Entry command : built.commands()) {
            final String root = command.name();
            if (root.isEmpty() || !command.permitted(sender)) continue;
            if (LEGACY_NAMES.contains(root) || "help".equals(root)) continue;

            final String syntax = "/uwg " + command.syntax();
            Component line = CommandText.suggestable(
                CommandText.syntax(syntax), syntax + " ", "Click to put this in your chat box");
            if (!command.description().isEmpty()) {
                line = line
                    .append(Component.text("  —  ", CommandText.PUNCTUATION))
                    .append(Component.text(command.description(), CommandText.DESCRIPTION));
            }
            sections.computeIfAbsent(HELP_SECTIONS.getOrDefault(root, "other"), _ -> new ArrayList<>())
                .add(line);
        }
        for (final List<Component> lines : sections.values()) {
            lines.sort(Comparator.comparing(line -> PlainTextComponentSerializer.plainText().serialize(line)));
        }
        return sections;
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define <id>")
    @CommandDescription("Define a region from your selection, cuboid or polygon")
    @Permission("uworldguard.region.define")
    public void define(final CommandSender sender, @Argument("id") final String id) {
        fromSelection(sender, id, false);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine <id>")
    @CommandDescription("Reshape a region to your selection, keeping its flags, members and priority")
    @Permission("uworldguard.region.redefine")
    public void redefine(
        final CommandSender sender, @Argument(value = "id", suggestions = "region-ids") final String id
    ) {
        fromSelection(sender, id, true);
    }

    /**
     * Takes the shape from the selection itself, as WorldGuard does: a {@code //sel poly} selection
     * defines a polygon spanning the selection's own Y range, anything else the bounding cuboid.
     * {@code define-polygon} remains the way to give a polygon a Y range of your own.
     */
    private void fromSelection(final CommandSender sender, final String id, final boolean replace) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final Selection sel = selection.getSelection(player);
        if (sel == null) {
            error(sender, "Make a selection first.");
            return;
        }
        if (!sel.world().equals(player.getWorld())) {
            error(sender, "Your selection is in <aqua><world></aqua>. Go there to define it, or select again here.",
                Placeholder.unparsed("world", sel.world().getName()));
            return;
        }

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        final List<BlockVector3> points = selection.getPolygon(player);
        if (points == null || points.size() < 3) {
            apply(sender, player.getWorld(), regionManager, new ProtectedCuboidRegion(id, sel.min(), sel.max()), replace);
            return;
        }

        try {
            apply(sender, player.getWorld(), regionManager,
                new ProtectedPolygonRegion(id, points, sel.min().y(), sel.max().y()), replace);
        } catch (final IllegalArgumentException e) {
            error(sender, e.getMessage());
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define <id> cylinder <radiusX> <radiusZ> <minY> <maxY>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define-cylinder <id> <radiusX> <radiusZ> <minY> <maxY>")
    @CommandDescription("Define a cylinder region at your location")
    @Permission("uworldguard.region.define")
    public void defineCylinder(
        final CommandSender sender,
        @Argument("id") final String id,
        @Argument("radiusX") final int radiusX,
        @Argument("radiusZ") final int radiusZ,
        @Argument("minY") final int minY,
        @Argument("maxY") final int maxY
    ) {
        cylinder(sender, id, radiusX, radiusZ, minY, maxY, false);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine <id> cylinder <radiusX> <radiusZ> <minY> <maxY>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine-cylinder <id> <radiusX> <radiusZ> <minY> <maxY>")
    @CommandDescription("Reshape a region into a cylinder at your location, keeping its settings")
    @Permission("uworldguard.region.redefine")
    public void redefineCylinder(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument("radiusX") final int radiusX,
        @Argument("radiusZ") final int radiusZ,
        @Argument("minY") final int minY,
        @Argument("maxY") final int maxY
    ) {
        cylinder(sender, id, radiusX, radiusZ, minY, maxY, true);
    }

    private void cylinder(
        final CommandSender sender, final String id, final int radiusX, final int radiusZ,
        final int minY, final int maxY, final boolean replace
    ) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        @NotNull final Location loc = player.getLocation();
        try {
            apply(sender, player.getWorld(), regionManager, new ProtectedCylinderRegion(
                id, loc.getBlockX(), loc.getBlockZ(), radiusX, radiusZ, minY, maxY), replace);
        } catch (final IllegalArgumentException e) {
            error(sender, e.getMessage());
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define <id> sphere <radiusX> <radiusY> <radiusZ>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define-sphere <id> <radiusX> <radiusY> <radiusZ>")
    @CommandDescription("Define a sphere region at your location")
    @Permission("uworldguard.region.define")
    public void defineSphere(
        final CommandSender sender,
        @Argument("id") final String id,
        @Argument("radiusX") final int radiusX,
        @Argument("radiusY") final int radiusY,
        @Argument("radiusZ") final int radiusZ
    ) {
        sphere(sender, id, radiusX, radiusY, radiusZ, false);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine <id> sphere <radiusX> <radiusY> <radiusZ>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine-sphere <id> <radiusX> <radiusY> <radiusZ>")
    @CommandDescription("Reshape a region into a sphere at your location, keeping its settings")
    @Permission("uworldguard.region.redefine")
    public void redefineSphere(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument("radiusX") final int radiusX,
        @Argument("radiusY") final int radiusY,
        @Argument("radiusZ") final int radiusZ
    ) {
        sphere(sender, id, radiusX, radiusY, radiusZ, true);
    }

    private void sphere(
        final CommandSender sender, final String id, final int radiusX, final int radiusY,
        final int radiusZ, final boolean replace
    ) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        final Location loc = player.getLocation();
        try {
            apply(sender, player.getWorld(), regionManager, new ProtectedSphereRegion(
                id, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), radiusX, radiusY, radiusZ), replace);
        } catch (final IllegalArgumentException e) {
            error(sender, e.getMessage());
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define <id> polygon <minY> <maxY>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg define-polygon <id> <minY> <maxY>")
    @CommandDescription("Define a polygon region from your WorldEdit selection")
    @Permission("uworldguard.region.define")
    public void definePolygon(
        final CommandSender sender,
        @Argument("id") final String id,
        @Argument("minY") final int minY,
        @Argument("maxY") final int maxY
    ) {
        polygon(sender, id, minY, maxY, false);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine <id> polygon <minY> <maxY>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg redefine-polygon <id> <minY> <maxY>")
    @CommandDescription("Reshape a region to your WorldEdit polygon, keeping its settings")
    @Permission("uworldguard.region.redefine")
    public void redefinePolygon(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument("minY") final int minY,
        @Argument("maxY") final int maxY
    ) {
        polygon(sender, id, minY, maxY, true);
    }

    private void polygon(
        final CommandSender sender, final String id, final int minY, final int maxY, final boolean replace
    ) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        final List<BlockVector3> points = selection.getPolygon(player);
        if (points == null || points.size() < 3) {
            error(sender, "Select a polygon with WorldEdit first (//sel poly).");
            return;
        }

        try {
            apply(sender, player.getWorld(), regionManager, new ProtectedPolygonRegion(id, points, minY, maxY), replace);
        } catch (final IllegalArgumentException e) {
            error(sender, e.getMessage());
        }
    }

    /**
     * The single point every {@code define*} and {@code redefine*} command funnels through, so the id
     * is validated once however the region was shaped. With {@code replace} the new shape takes over
     * the existing region's flags, members, priority and children instead of claiming a free id.
     */
    private void apply(
        final CommandSender sender, final World world, final RegionManager regionManager,
        final ProtectedRegion region, final boolean replace
    ) {
        final TagResolver idTag = Placeholder.unparsed("id", region.getId());
        if (!ProtectedRegion.isValidId(region.getId())) {
            error(sender, "Region names may only use letters, digits, <aqua>_</aqua> and "
                    + "<aqua>-</aqua>, up to <aqua><max></aqua> characters.",
                Placeholder.unparsed("max", Integer.toString(ProtectedRegion.MAX_ID_LENGTH)));
            return;
        }
        final RegionEditor editor = new RegionEditorImpl(world, regionManager);

        if (replace) {
            switch (editor.redefine(region, sender)) {
                case APPLIED -> success(sender, "Redefined region <aqua><id></aqua>.", idTag);
                case NOT_FOUND -> error(sender, "No region named <aqua><id></aqua>.", idTag);
                case INVALID -> error(sender, "The global region covers the whole world and has no shape to redefine.");
                default -> {
                }
            }
            return;
        }

        switch (editor.create(region, sender)) {
            case APPLIED -> success(sender, "Created region <aqua><id></aqua>.", idTag);
            case ALREADY_EXISTS -> error(sender, "A region named <aqua><id></aqua> already exists.", idTag);
            default -> {
            }
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg remove <id>")
    @CommandDescription("Remove a region")
    @Permission("uworldguard.region.remove")
    public void remove(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;

        switch (editor.remove(id, sender)) {
            case APPLIED -> success(sender, "Removed region <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            case NOT_FOUND -> error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            case INVALID -> error(sender, "The global region cannot be removed.");
            default -> {
            }
        }
    }

    /**
     * Regions shown per page of {@code /uwg list}, sized to leave the chat history readable.
     */
    private static final int PAGE_SIZE = 8;

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg list [page]")
    @CommandDescription("List regions in this world, a page at a time")
    @Permission("uworldguard.region.list")
    public void list(
        final CommandSender sender,
        // A string, so a page that is not a number gets the reply below rather than Brigadier's.
        @Argument("page") @FlagYielding final @Nullable String pageArg,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final int page;
        try {
            page = pageArg == null || pageArg.isBlank() ? 1 : Integer.parseInt(pageArg.trim());
        } catch (final NumberFormatException e) {
            error(sender, "The page has to be a whole number.");
            return;
        }
        final World world = worldFor(sender, worldName);
        if (world == null) return;
        final RegionManager regionManager = managerIn(sender, world);
        if (regionManager == null) return;
        final String elsewhere = worldName == null ? "" : " -w " + world.getName();

        final List<ProtectedRegion> regions = regionManager.uwgRegionsById();
        if (regions.isEmpty()) {
            note(sender, "No regions in this world yet. Make a selection, then run /uwg define <name>.");
            return;
        }

        final int pages = (regions.size() + PAGE_SIZE - 1) / PAGE_SIZE;
        final int index = Math.clamp(page, 1, pages);
        final int from = (index - 1) * PAGE_SIZE;
        final int to = Math.min(from + PAGE_SIZE, regions.size());

        Component message = CommandText.header(regions.size()
                + (regions.size() == 1 ? " region in " : " regions in ") + world.getName())
            .append(Component.text("   page " + index + "/" + pages, CommandText.PUNCTUATION));

        for (int i = from; i < to; i++) {
            final ProtectedRegion region = regions.get(i);
            message = message.append(Component.newline()).append(CommandText.runnable(
                Component.text()
                    .append(Component.text("  • ", CommandText.PUNCTUATION))
                    .append(Component.text(region.getId(), CommandText.REGION))
                    .append(Component.text("  " + region.getType().name().toLowerCase(Locale.ROOT)
                            + ", priority " + region.getPriority()
                            + ", " + (region.getOwners().size() + region.getMembers().size()) + " trusted",
                        CommandText.DESCRIPTION))
                    .build(),
                "/uwg info " + region.getId() + elsewhere,
                "Click for details about " + region.getId()));
        }

        if (pages > 1) {
            message = message.append(Component.newline()).append(pager(index, pages, elsewhere));
        }
        sender.sendMessage(message);
    }

    /**
     * Previous/next controls for a paged listing. Both stay in place when unavailable but render dim
     * and inert, so the row does not jump around as you page through it.
     */
    private static Component pager(final int page, final int pages, final String elsewhere) {
        final Component previous = page > 1
            ? CommandText.runnable(Component.text("‹ prev", CommandText.LITERAL),
            "/uwg list " + (page - 1) + elsewhere, "Page " + (page - 1))
            : Component.text("‹ prev", CommandText.PUNCTUATION);
        final Component next = page < pages
            ? CommandText.runnable(Component.text("next ›", CommandText.LITERAL),
            "/uwg list " + (page + 1) + elsewhere, "Page " + (page + 1))
            : Component.text("next ›", CommandText.PUNCTUATION);
        return Component.text()
            .append(Component.text("  ", CommandText.DESCRIPTION))
            .append(previous)
            .append(Component.text("   ·   ", CommandText.PUNCTUATION))
            .append(next)
            .build();
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg here")
    @CommandDescription("Show the regions you are standing in")
    @Permission("uworldguard.region.info")
    public void here(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager manager = managerIn(sender, player.getWorld());
        if (manager == null) return;

        final ApplicableRegionSet set = container.createQuery().getApplicableRegions(player);
        final List<ProtectedRegion> regions = set.getRegions();
        if (regions.isEmpty()) {
            note(sender, "You are not standing in any region.");
            return;
        }

        final UUID uuid = player.getUniqueId();
        Component message = CommandText.header(regions.size()
            + (regions.size() == 1 ? " region here" : " regions here, strongest first"));
        for (final ProtectedRegion region : regions) {
            final String standing = region.isOwner(uuid) ? "owner"
                : region.isMember(uuid) ? "member" : "visitor";
            message = message.append(Component.newline()).append(CommandText.runnable(
                Component.text()
                    .append(Component.text("  • ", CommandText.PUNCTUATION))
                    .append(Component.text(region.getId(), CommandText.REGION))
                    .append(Component.text("  priority " + region.getPriority() + ", you are ",
                        CommandText.DESCRIPTION))
                    .append(Component.text(standing, "visitor".equals(standing)
                        ? CommandText.PUNCTUATION : CommandText.REQUIRED))
                    .build(),
                "/uwg info " + region.getId(),
                "Click for details about " + region.getId()));
        }
        // The same checks placing and breaking make. canBuild alone said "no" wherever a passthrough
        // region allowed block-place and block-break, while the player could build there.
        message = message.append(Component.newline())
            .append(Component.text("  You may place blocks here: ", CommandText.DESCRIPTION))
            .append(yesNo(set.testBuild(uuid, Flags.BLOCK_PLACE)))
            .append(Component.text(", break: ", CommandText.DESCRIPTION))
            .append(yesNo(set.testBuild(uuid, Flags.BLOCK_BREAK)));
        final Location at = player.getLocation();
        final int overlapping = manager.regionsOverlappingChunk(at.getBlockX(), at.getBlockZ());
        message = message.append(Component.newline()).append(Component.text(
            "  Regions over this chunk: " + overlapping
                + (overlapping > RegionManager.cachedChunkLimit() ? " (too many to cache lookups)" : ""),
            CommandText.DESCRIPTION));
        sender.sendMessage(message);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg bypass")
    @CommandDescription("Toggle your own region bypass off or on")
    @Permission(Bypass.NODE)
    public void bypass(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final boolean on = Bypass.toggle(player);
        plugin.refreshState(player);
        if (on) {
            success(sender, "Bypass <green>on</green>, region protections no longer apply to you. "
                + "It turns itself off when you log out.");
        } else {
            note(sender, "Bypass <red>off</red>, you are treated as an ordinary player. "
                + "Run <aqua>/uwg bypass</aqua> again to turn it back on.");
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg debug")
    @CommandDescription("Toggle explanations of which flag refused you and which region set it")
    @Permission(DenyDebug.NODE)
    public void debug(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        if (DenyDebug.toggle(player)) {
            success(sender, "Debug <green>on</green>. Each time a region refuses you something, you are told "
                + "which flag did it and which region set it. It turns itself off when you log out.");
        } else {
            note(sender, "Debug <red>off</red>.");
        }
    }

    /**
     * Loads a region's bounds back into the player's selection, the step that makes {@code redefine}
     * usable for a small correction: overshooting a region by a block otherwise means placing both
     * corners again by hand, when the region already knows where they are.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg select <id>")
    @CommandDescription("Set your selection to a region's bounds")
    @Permission("uworldguard.region.select")
    public void select(final CommandSender sender, @Argument(value = "id", suggestions = "region-ids") final String id) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerFor(sender, null);
        if (regionManager == null) return;

        final ProtectedRegion region = regionManager.getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }
        if (region.getType() == RegionType.GLOBAL) {
            error(sender, "The global region covers the whole world and has no bounds to select.");
            return;
        }

        final BlockVector3 min = region.getMinimumPoint();
        final BlockVector3 max = region.getMaximumPoint();
        selection.setSelection(player, new Selection(player.getWorld(), min, max));

        final String shape = region.getType() == RegionType.CUBOID ? "" : " (bounding box)";
        success(sender, "Selected <aqua><id></aqua><shape>: <aqua><size></aqua> blocks.",
            Placeholder.unparsed("id", region.getId()),
            Placeholder.unparsed("shape", shape),
            Placeholder.unparsed("size", (max.x() - min.x() + 1) + "x"
                + (max.y() - min.y() + 1) + "x" + (max.z() - min.z() + 1)));
    }

    /**
     * Go to a region. A {@code teleport} flag decides where. Without one the landing spot is the
     * middle of the region's top face, which is where the region menu's right-click has always put
     * people. A {@code teleport-message} on the region replaces the confirmation line, and an empty
     * one silences it.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg teleport|tp <id>")
    @CommandDescription("Teleport to a region")
    @Permission("uworldguard.region.teleport")
    public void teleport(final CommandSender sender, @Argument(value = "id", suggestions = "region-ids") final String id) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerFor(sender, null);
        if (regionManager == null) return;

        final ProtectedRegion region = regionManager.getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        final String flagged = region.getFlagGroup(Flags.TELEPORT).contains(region.getAssociation(player.getUniqueId()))
            ? region.getFlag(Flags.TELEPORT) : null;
        if (flagged != null && !flagged.isBlank()) {
            final Location target = Locations.parse(messages.expand(player, flagged));
            if (target == null) {
                error(sender, "<aqua><id></aqua>'s teleport flag is not a location: <value>.",
                    Placeholder.unparsed("id", region.getId()),
                    Placeholder.unparsed("value", flagged));
                return;
            }
            arrive(sender, player, region, target);
            return;
        }
        if (region.getType() == RegionType.GLOBAL) {
            error(sender, "The global region covers the whole world, so there is nowhere in"
                + " particular to go. Give it a teleport flag if you want one.");
            return;
        }

        final BlockVector3 min = region.getMinimumPoint();
        final BlockVector3 max = region.getMaximumPoint();
        arrive(sender, player, region, new Location(player.getWorld(),
            (min.x() + max.x()) / 2.0 + 0.5, max.y() + 1, (min.z() + max.z()) / 2.0 + 0.5));
    }

    private void arrive(
        final CommandSender sender, final Player player, final ProtectedRegion region, final Location target
    ) {
        player.teleportAsync(target);
        final String custom = region.getFlagGroup(Flags.TELEPORT_MESSAGE).contains(region.getAssociation(player.getUniqueId()))
            ? region.getFlag(Flags.TELEPORT_MESSAGE) : null;
        if (custom == null) {
            success(sender, "Teleported to <aqua><id></aqua>.", Placeholder.unparsed("id", region.getId()));
        } else if (!custom.isBlank()) {
            player.sendMessage(messages.render(custom, player));
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg info|i [id]")
    @CommandDescription("Show details about a region, by default the one you are standing in")
    @Permission("uworldguard.region.info")
    public void info(
        final CommandSender sender,
        // greedy up to the flags, so an id with letters Brigadier's word refuses still reads
        @Argument(value = "id", suggestions = "region-ids") @FlagYielding final @Nullable String id,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final RegionManager regionManager = managerFor(sender, worldName);
        if (regionManager == null) return;

        final ProtectedRegion region = named(sender, regionManager, blankToNull(id), "info");
        if (region == null) return;

        final ProtectedRegion parent = region.getParent();
        final int flagCount = region.getFlags().size();

        Component card = CommandText.header("Region " + region.getId())
            .append(Component.newline())
            .append(CommandText.field("Type", region.getType().name().toLowerCase(Locale.ROOT)))
            .append(Component.newline())
            .append(CommandText.field("Priority", String.valueOf(region.getPriority())))
            .append(Component.newline())
            .append(CommandText.field("Parent", parent == null
                ? Component.text("none", CommandText.PUNCTUATION)
                : CommandText.runnable(Component.text(parent.getId(), CommandText.REGION),
                "/uwg info " + parent.getId() + (worldName == null ? "" : " -w " + worldName),
                "Click for details about " + parent.getId())))
            .append(Component.newline())
            .append(CommandText.field("Owners", trusted(region.getOwners())))
            .append(Component.newline())
            .append(CommandText.field("Members", trusted(region.getMembers())));

        card = card.append(Component.newline()).append(CommandText.field("Flags",
            CommandText.runnable(
                Component.text(flagCount + (flagCount == 0 ? " set" : " set, click to list"),
                    CommandText.VALUE),
                "/uwg flags " + region.getId() + (worldName == null ? "" : " -w " + worldName),
                "List the flags on " + region.getId())));

        sender.sendMessage(card.append(alsoHere(sender, worldName, region, "info")));
    }

    /**
     * WorldGuard's {@code /rg flags}: every flag set on a region, each one clickable to edit. Leaving
     * the id out picks the region you are standing in, so a server with many look-alike arena names
     * never has to tab through them.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg flags [id]")
    @CommandDescription("List a region's flags, by default the region you are standing in")
    @Permission("uworldguard.region.info")
    public void flags(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") @FlagYielding final @Nullable String id,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final RegionManager regionManager = managerFor(sender, worldName);
        if (regionManager == null) return;

        final ProtectedRegion region = named(sender, regionManager, blankToNull(id), "flags");
        if (region == null) return;

        // The value yields to flags, so -w goes last.
        final String world = worldName == null ? "" : " -w " + worldName;
        final String edit = "/uwg flag " + region.getId() + " ";
        final Map<Flag<?>, Object> set = region.getFlags();
        Component list = CommandText.header("Flags on " + region.getId() + " (priority "
            + region.getPriority() + ")");
        if (set.isEmpty()) {
            list = list.append(Component.newline())
                .append(Component.text("  None set.", CommandText.DESCRIPTION));
        }
        final List<Flag<?>> sorted = new ArrayList<>(set.keySet());
        sorted.sort(Comparator.comparing(Flag::getName));
        for (final Flag<?> flag : sorted) {
            final String value = inputOf(flag, set.get(flag));
            final RegionGroup group = region.getExplicitFlagGroup(flag);
            final Component line = Component.text()
                .append(Component.text("  • ", CommandText.PUNCTUATION))
                .append(Component.text(flag.getName(), CommandText.REGION))
                .append(Component.text(": ", CommandText.PUNCTUATION))
                .append(Component.text(value, valueColour(set.get(flag))))
                .append(group == null ? Component.empty()
                    : Component.text("  (" + group.serialized() + ")", CommandText.DESCRIPTION))
                .build();
            final String suggestion = edit + flag.getName() + " " + value + world;
            // The chat box cuts input at 256, which would save a truncated value or drop -w.
            list = list.append(Component.newline()).append(suggestion.length() <= CHAT_INPUT_LIMIT
                ? CommandText.suggestable(line, suggestion, "Click to edit " + flag.getName())
                : line.hoverEvent(HoverEvent.showText(Component.text(
                "Too long to edit from chat. Use /uwg menu " + region.getId(), CommandText.DESCRIPTION))));
        }
        if (worldName == null) {
            list = list.append(Component.newline()).append(CommandText.suggestable(
                Component.text("  [+ set a flag]", CommandText.REQUIRED), edit,
                "Click to set a flag on " + region.getId()));
        }
        sender.sendMessage(list.append(alsoHere(sender, worldName, region, "flags")));
    }

    private static Component yesNo(final boolean yes) {
        return yes ? Component.text("yes", NamedTextColor.GREEN) : Component.text("no", NamedTextColor.RED);
    }

    private static NamedTextColor valueColour(final Object value) {
        return value == State.ALLOW || Boolean.TRUE.equals(value) ? NamedTextColor.GREEN
            : value == State.DENY || Boolean.FALSE.equals(value) ? NamedTextColor.RED : NamedTextColor.WHITE;
    }

    private static @Nullable String blankToNull(final @Nullable String id) {
        return id == null || id.isBlank() ? null : id.trim();
    }

    /**
     * The region {@code id} names, or with no id the strongest region the player stands in, falling
     * back to the world's global region. When {@code manager} is another world's, as {@code -w} picks,
     * the player stands in none of its regions, so it is that world's global region. The console
     * stands nowhere, so it also gets the global region of the world it named. Reports why there is
     * none.
     */
    private @Nullable ProtectedRegion named(
        final CommandSender sender, final RegionManager manager, final @Nullable String id, final String command
    ) {
        if (id != null) {
            final ProtectedRegion region = manager.getRegion(id);
            if (region == null) {
                error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            }
            return region;
        }
        if (!(sender instanceof Player player)) {
            final ProtectedRegion global = manager.getRegion(GlobalProtectedRegion.ID);
            if (global == null) {
                error(sender, "Name a region: <aqua>/uwg " + command + " <id></aqua>.");
            }
            return global;
        }
        final List<ProtectedRegion> here = container.get(player.getWorld()) == manager
            ? container.createQuery().getApplicableRegions(player).getRegions()
            : List.of();
        final ProtectedRegion region = here.isEmpty() ? manager.getRegion(GlobalProtectedRegion.ID) : here.getFirst();
        if (region == null) {
            error(sender, "You are not standing in any region.");
        }
        return region;
    }

    /**
     * With no id given, the other regions the player stands in, each a click away, so picking the
     * strongest is never a dead end when they meant another.
     */
    private Component alsoHere(
        final CommandSender sender, final @Nullable String worldName, final ProtectedRegion shown, final String command
    ) {
        if (worldName != null || !(sender instanceof Player player)) {
            return Component.empty();
        }
        final List<ProtectedRegion> here = container.createQuery().getApplicableRegions(player).getRegions();
        if (here.size() < 2 || !here.contains(shown)) {
            return Component.empty();
        }
        Component line = Component.newline().append(Component.text("  Also here: ", CommandText.DESCRIPTION));
        boolean first = true;
        for (final ProtectedRegion other : here) {
            if (other == shown) continue;
            if (!first) line = line.append(Component.text(", ", CommandText.PUNCTUATION));
            first = false;
            line = line.append(CommandText.runnable(Component.text(other.getId(), CommandText.REGION),
                "/uwg " + command + " " + other.getId(), "Click for " + command + " of " + other.getId()));
        }
        return line;
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg flag <id> <flag> [value]")
    @CommandDescription("Set or clear a flag on a region (-g to limit who it applies to)")
    @Permission("uworldguard.region.flag")
    public void flag(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "flag", suggestions = "flags") final String flagName,
        @CommandFlag(value = "group", aliases = "g",
            suggestions = "flag-groups") final @Nullable String groupName,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName,
        @Argument(value = "value", suggestions = "flag-values") @FlagYielding final @Nullable String value
    ) {
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;
        final Player player = sender instanceof Player online ? online : null;

        final ProtectedRegion region = editor.manager().getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        final Flag<?> flag = Flags.get(flagName);
        if (flag == null) {
            error(sender, "Unknown flag <aqua><flag></aqua>.", Placeholder.unparsed("flag", flagName));
            return;
        }
        if (!RegionEdits.mayEditFlag(sender, flag)) {
            return;
        }

        RegionGroup group = null;
        if (groupName != null) {
            group = RegionGroup.parse(groupName);
            if (group == null) {
                error(sender, "Unknown group <aqua><group></aqua>. Use one of: "
                        + "all, members, owners, nonmembers, nonowners, none.",
                    Placeholder.unparsed("group", groupName));
                return;
            }
        }

        final TagResolver flagTag = Placeholder.unparsed("flag", flag.getName());
        if (value == null || value.isBlank()) {
            if (group != null) {
                switch (editor.setFlagGroup(region, flag, group, sender)) {
                    case APPLIED, UNCHANGED -> success(sender,
                        "Flag <aqua><flag></aqua> now applies to <aqua><group></aqua>.",
                        flagTag, Placeholder.unparsed("group", group.serialized()));
                    case INVALID -> error(sender, "Flag <aqua><flag></aqua> is not set on that region, so"
                        + " there is nothing to qualify.", flagTag);
                    default -> {
                    }
                }
                return;
            }
            final EditResult cleared = editor.setFlag(region, flag, null, sender);
            if (cleared == EditResult.APPLIED || cleared == EditResult.UNCHANGED) {
                success(sender, "Cleared flag <aqua><flag></aqua>.", flagTag);
            }
            return;
        }

        final Object parsed = flag.parse(value, player);
        if (parsed == null) {
            final List<String> unreadable = flag.unreadableTokens(value);
            if (unreadable.isEmpty()) {
                error(sender, "Invalid value for flag <aqua><flag></aqua>.", flagTag);
            } else {
                error(sender, "Invalid value for flag <aqua><flag></aqua>. Not understood: <bad>.", flagTag,
                    Placeholder.unparsed("bad", String.join(", ", unreadable)));
            }
            return;
        }
        final EditResult set = storeFlag(editor, region, flag, parsed, group, sender);
        if (set != EditResult.APPLIED && set != EditResult.UNCHANGED) {
            return;
        }

        final boolean qualified = group != null && group != RegionGroup.ALL;
        success(sender, "Set flag <aqua><flag></aqua> to <aqua><value></aqua>"
                + (qualified ? " for <aqua><group></aqua>" : "") + ".",
            Placeholder.unparsed("flag", flag.getName()),
            Placeholder.unparsed("value", value),
            Placeholder.unparsed("group", qualified ? group.serialized() : ""));
    }

    @Suggestions("flag-groups")
    public List<String> suggestFlagGroups(final SuggestionContext ctx, final String input) {
        return List.of("all", "members", "owners", "nonmembers", "nonowners", "none");
    }

    /**
     * A region's priority, set either as a number or as an ordering: {@code /uwg priority shop 10},
     * or {@code /uwg priority shop>spawn} to say shop wins without inventing a number for it.
     *
     * <p>Picking numbers is the part operators get wrong, because the number that works depends on
     * every other region's number and none of them are on screen. Stating the relationship is what
     * they actually know. Numbers stay underneath, so everything reading a priority still reads an
     * int and nothing else in the plugin changes.
     *
     * <p>Both spellings share one command because commands dispatch on a literal tree, not on how
     * many arguments were typed: two commands under {@code priority} taking a variable first argument
     * are ambiguous, and {@link CommandTree} refuses to build.
     *
     * <p>The rest of the line is one greedy argument split here, {@code -w} included. A single-word
     * argument becomes Brigadier's {@code word}, which stops at {@code >}, so Paper refused
     * {@code shop>spawn} before the command ever ran.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg priority <args>")
    @CommandDescription("Set a region's priority, or order regions with shop>spawn (-w <world> for another world)")
    @Permission("uworldguard.region.priority")
    public void priority(
        final CommandSender sender,
        @Argument(value = "args", suggestions = "priority-args") @Greedy final String args
    ) {
        final List<String> words = new ArrayList<>(List.of(args.trim().split("\\s+")));
        String worldName = null;
        for (int i = 0; i < words.size() - 1; i++) {
            if (words.get(i).equals("-w") || words.get(i).equals("--world")) {
                worldName = words.get(i + 1);
                words.subList(i, i + 2).clear();
                break;
            }
        }
        if (words.isEmpty()) {
            error(sender, "Name a region, like <aqua>/uwg priority <id> 10 -w <world></aqua>, or an order,"
                    + " like <aqua>/uwg priority shop>spawn -w <world></aqua>.",
                Placeholder.unparsed("id", "<id>"), Placeholder.unparsed("world", "<world>"));
            return;
        }
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;

        final String joined = String.join(" ", words);
        if (joined.indexOf('>') >= 0) {
            priorityOrder(sender, editor, joined);
            return;
        }

        final String[] parts = words.toArray(new String[0]);
        final String id = parts[0];
        final ProtectedRegion region = editor.manager().getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }
        Integer priority = null;
        if (parts.length == 2) {
            try {
                priority = Integer.parseInt(parts[1]);
            } catch (final NumberFormatException e) {
                priority = null;
            }
        }
        if (priority == null) {
            error(sender, "Give a number, like <aqua>/uwg priority <id> 10</aqua>, or an order, like"
                + " <aqua>/uwg priority shop>spawn</aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        final EditResult result = editor.setPriority(region, priority, sender);
        if (result == EditResult.APPLIED || result == EditResult.UNCHANGED) {
            success(sender, "Set priority of <aqua><id></aqua> to <aqua><priority></aqua>.",
                Placeholder.unparsed("id", id), Placeholder.unparsed("priority", Integer.toString(priority)));
        }
    }

    /**
     * Renumbers the named regions so they rank in the order given, highest first.
     *
     * <p>Regions not named keep the priorities they have. The named ones become a run spaced
     * {@link #PRIORITY_STEP} apart, topped at the highest priority any of them already held, so the
     * group never sinks below where it was and the gaps leave room to slot something between two of
     * them later without another reorder.
     */
    private void priorityOrder(final CommandSender sender, final RegionEditor editor, final String order) {
        final RegionManager regionManager = editor.manager();
        final String[] names = order.split(">");
        final List<ProtectedRegion> chain = new ArrayList<>(names.length);
        for (final String raw : names) {
            final String name = raw.trim();
            if (name.isEmpty()) {
                error(sender, "Empty name in <aqua><order></aqua>.", Placeholder.unparsed("order", order));
                return;
            }
            final ProtectedRegion region = regionManager.getRegion(name);
            if (region == null) {
                error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", name));
                return;
            }
            if (chain.contains(region)) {
                error(sender, "<aqua><id></aqua> is named twice.", Placeholder.unparsed("id", region.getId()));
                return;
            }
            chain.add(region);
        }
        if (chain.size() < 2) {
            error(sender, "Name at least two regions, like <aqua>/uwg priority shop>spawn</aqua>.");
            return;
        }

        if (applyOrder(editor, chain, sender)) {
            success(sender, "Priority order set: <aqua><order></aqua>.",
                Placeholder.unparsed("order", describe(chain)));
        }
    }

    /**
     * Renumbers {@code chain} so it ranks in the order given, highest first, as one edit. Shared by
     * the command and the dialog so the two cannot drift into different rules.
     *
     * @return whether the order now holds
     */
    private static boolean applyOrder(
        final RegionEditor editor, final List<ProtectedRegion> chain, final CommandSender actor
    ) {
        int top = (chain.size() - 1) * PRIORITY_STEP;
        for (final ProtectedRegion region : chain) {
            top = Math.max(top, region.getPriority());
        }
        final Map<ProtectedRegion, Integer> priorities = new LinkedHashMap<>();
        for (int i = 0; i < chain.size(); i++) {
            priorities.put(chain.get(i), top - i * PRIORITY_STEP);
        }
        final EditResult result = editor.setPriorities(priorities, actor);
        return result == EditResult.APPLIED || result == EditResult.UNCHANGED;
    }

    private static String describe(final List<ProtectedRegion> chain) {
        final StringBuilder summary = new StringBuilder(64);
        for (int i = 0; i < chain.size(); i++) {
            if (i > 0) {
                summary.append(" > ");
            }
            summary.append(chain.get(i).getId()).append(' ').append(chain.get(i).getPriority());
        }
        return summary.toString();
    }

    /**
     * The same reorder as a dialog, for when you know which region should win but not what either is
     * called. Opens on {@code /uwg priority} with nothing after it.
     */
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg priority")
    @CommandDescription("Pick which region wins, without typing names")
    @Permission("uworldguard.region.priority")
    public void priorityDialog(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionEditor editor = editorFor(sender, null);
        if (editor == null) return;

        PriorityDialog.open(player, editor.manager(), (viewer, chain) -> {
            if (applyOrder(editor, chain, viewer)) {
                viewer.sendMessage(Messages.format("<green>Priority order set: <aqua><order></aqua>.",
                    Placeholder.unparsed("order", describe(chain))));
            }
        });
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg parent <id> [parent]")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg setparent <id> [parent]")
    @CommandDescription("Set a region's parent, or clear it by naming no parent")
    @Permission("uworldguard.region.setparent")
    public void setParent(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "parent", suggestions = "region-ids") final @Nullable String parentId,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;

        final ProtectedRegion region = editor.manager().getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        if (parentId == null) {
            final EditResult cleared = editor.setParent(region, null, sender);
            if (cleared == EditResult.APPLIED || cleared == EditResult.UNCHANGED) {
                success(sender, "Cleared the parent of <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            }
            return;
        }

        final ProtectedRegion parent = editor.manager().getRegion(parentId);
        if (parent == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", parentId));
            return;
        }

        switch (editor.setParent(region, parent, sender)) {
            case APPLIED, UNCHANGED -> success(sender, "Set parent of <aqua><id></aqua> to <aqua><parent></aqua>.",
                Placeholder.unparsed("id", id), Placeholder.unparsed("parent", parentId));
            case INVALID -> error(sender, "That would create a circular parent relationship.");
            default -> {
            }
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg removeparent|unsetparent <id>")
    @CommandDescription("Remove a region's parent")
    @Permission("uworldguard.region.setparent")
    public void removeParent(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;

        final ProtectedRegion region = editor.manager().getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        switch (editor.setParent(region, null, sender)) {
            case APPLIED -> success(sender, "Cleared the parent of <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            case UNCHANGED -> error(sender, "Region <aqua><id></aqua> has no parent.", Placeholder.unparsed("id", id));
            default -> {
            }
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg menu")
    @CommandDescription("Open the region menu")
    @Permission("uworldguard.menu")
    public void menu(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        new RegionMenu(plugin, player.getWorld(), regionManager, selection, chatInput).open(player);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg settings")
    @CommandDescription("Open the settings menu")
    @Permission("uworldguard.settings")
    public void settings(final CommandSender sender) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        new SettingsMenu(plugin, messages, chatInput).open(player);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg reload")
    @CommandDescription("Reload messages and config, and retry worlds whose regions did not load")
    @Permission("uworldguard.reload")
    public void reload(final CommandSender sender) {
        if (container.isLockedUntilRestart()) {
            error(sender, NOT_STARTED);
            return;
        }
        messages.reload();
        final String problem = plugin.reloadSettings();
        if (problem == null) {
            success(sender, "Reloaded messages and config. "
                + "<gray>(storage, selection.wand-item, updates.check and compatibility still need a restart.)");
        } else {
            error(sender, "Reloaded messages, but config.yml cannot be read: <problem>. The settings in force stay as"
                + " they are. Repair the file and run this again.", Placeholder.unparsed("problem", problem));
        }
        SettingNotice.tell(sender, container);
        retryLocked(sender);
    }

    /**
     * Loads the regions of locked worlds again, after an admin has repaired them, and tells the sender
     * how each world came out.
     */
    void retryLocked(final CommandSender sender) {
        final List<String> locked = container.retryLocked((world, reason) -> {
            if (reason == null) {
                success(sender, "The regions of <aqua><world></aqua> are loaded, so it is unlocked.",
                    Placeholder.unparsed("world", world));
            } else {
                error(sender, "<aqua><world></aqua> stays locked, its regions could not be loaded: <reason>",
                    Placeholder.unparsed("world", world), Placeholder.unparsed("reason", reason));
            }
        });
        if (!locked.isEmpty()) {
            note(sender, "Loading the regions of locked worlds again: <aqua><worlds></aqua>",
                Placeholder.unparsed("worlds", String.join(", ", locked)));
        }
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg menu <id>")
    @CommandDescription("Open the flag menu for a region")
    @Permission("uworldguard.menu")
    public void menu(final CommandSender sender, @Argument(value = "id", suggestions = "region-ids") final String id) {
        final Player player = asPlayer(sender);
        if (player == null) return;

        final RegionManager regionManager = managerIn(sender, player.getWorld());
        if (regionManager == null) return;

        final ProtectedRegion region = regionManager.getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }

        new FlagMenu(player.getWorld(), regionManager, region, chatInput, null).open(player);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg owner add <id> <player>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg addowner <id> <player>")
    @CommandDescription("Add an owner to a region")
    @Permission("uworldguard.region.members")
    public void addOwner(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "player", suggestions = "players") @Greedy @FlagYielding final String playerName,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        member(sender, worldName, id, playerName, true, true);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg owner remove <id> <player>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg removeowner <id> <player>")
    @CommandDescription("Remove an owner from a region")
    @Permission("uworldguard.region.members")
    public void removeOwner(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "player", suggestions = "players") @Greedy @FlagYielding final String playerName,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        member(sender, worldName, id, playerName, true, false);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg member add <id> <player>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg addmember <id> <player>")
    @CommandDescription("Add a member to a region")
    @Permission("uworldguard.region.members")
    public void addMember(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "player", suggestions = "players") @Greedy @FlagYielding final String playerName,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        member(sender, worldName, id, playerName, false, true);
    }

    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg member remove <id> <player>")
    @Command("uworldguard|uwg|worldguard|wg|region|regions|rg removemember <id> <player>")
    @CommandDescription("Remove a member from a region")
    @Permission("uworldguard.region.members")
    public void removeMember(
        final CommandSender sender,
        @Argument(value = "id", suggestions = "region-ids") final String id,
        @Argument(value = "player", suggestions = "players") @Greedy @FlagYielding final String playerName,
        @CommandFlag(value = "world", aliases = "w",
            suggestions = "worlds") final @Nullable String worldName
    ) {
        member(sender, worldName, id, playerName, false, false);
    }

    /**
     * {@code playerName} is a greedy argument, because a single-word one becomes Brigadier's
     * {@code word}, which refuses the colon in {@code g:staff}. So it is checked for spaces here.
     */
    private void member(
        final CommandSender sender, final @Nullable String worldName, final String id, final String rawName,
        final boolean owner, final boolean add
    ) {
        final String playerName = rawName.trim();
        if (playerName.isEmpty() || playerName.indexOf(' ') >= 0) {
            error(sender, "Name one player, or a group as <aqua>g:name</aqua>.");
            return;
        }
        final RegionEditor editor = editorFor(sender, worldName);
        if (editor == null) return;

        final ProtectedRegion region = editor.manager().getRegion(id);
        if (region == null) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
            return;
        }
        final RegionMembershipChangeEvent.Role role =
            owner ? RegionMembershipChangeEvent.Role.OWNER : RegionMembershipChangeEvent.Role.MEMBER;

        final String groupName = RegionEditorImpl.groupName(playerName);
        if (groupName != null) {
            group(sender, editor, region, groupName, role, add);
            return;
        }

        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
            final OfflinePlayer target = Bukkit.getOfflinePlayer(playerName);
            if (add && !target.isOnline() && !target.hasPlayedBefore()) {
                error(sender, "No player named <aqua><player></aqua> has played here.",
                    Placeholder.unparsed("player", playerName));
                return;
            }
            final RegionManager current = managerIn(sender, editor.world());
            if (current == null) {
                return;
            }
            if (current != editor.manager()) {
                error(sender, "The regions of <aqua><world></aqua> were loaded again meanwhile, so nothing was changed."
                    + " Run the command again.", Placeholder.unparsed("world", editor.world().getName()));
                return;
            }
            final UUID uuid = target.getUniqueId();
            final EditResult result = add
                ? editor.addPlayer(region, role, uuid, sender)
                : editor.removePlayer(region, role, uuid, sender);
            if (result == EditResult.UNCHANGED && !add) {
                error(sender, "<aqua><player></aqua> is not one of the " + (owner ? "owners" : "members")
                        + " of <aqua><id></aqua>.",
                    Placeholder.unparsed("player", playerName),
                    Placeholder.unparsed("id", id));
                return;
            }
            switch (result) {
                case APPLIED, UNCHANGED -> success(sender, (add ? "Added " : "Removed ") + "<aqua><player></aqua> "
                        + (add ? "to" : "from") + " " + (owner ? "owners" : "members")
                        + " of <aqua><id></aqua>.",
                    Placeholder.unparsed("player", playerName),
                    Placeholder.unparsed("id", id));
                case NOT_FOUND -> error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", id));
                default -> {
                }
            }
        });
    }

    /**
     * A domain as one line: how many players it trusts, and which groups by name.
     *
     * <p>The count alone cannot be audited. A group is the one kind of trust an operator cannot
     * discover by looking at who is online, so setting {@code g:staff} and then having no way to see
     * it leaves them guessing whether it took. Player uuids stay a count — naming them means a disk
     * read each.
     */
    private static String trusted(final DefaultDomain domain) {
        final Set<String> groups = domain.getGroups();
        if (groups.isEmpty()) {
            return String.valueOf(domain.size());
        }
        return domain.getPlayers().size() + " + groups: " + String.join(", ", groups);
    }

    /**
     * The {@code g:staff} half of the member commands: trust everyone holding {@code group.staff}
     * rather than one uuid. Nothing to resolve, so this stays on the calling thread instead of taking
     * the offline-player detour the uuid path needs.
     */
    private void group(
        final CommandSender sender, final RegionEditor editor, final ProtectedRegion region,
        final String name, final RegionMembershipChangeEvent.Role role, final boolean add
    ) {
        if (name.isBlank()) {
            error(sender, "Name a group after <aqua>g:</aqua>, for example <aqua>g:staff</aqua>.");
            return;
        }

        final EditResult result = new RegionEditorImpl(editor.world(), editor.manager())
            .setGroupTrusted(region, role, name, add, sender);
        if (result == EditResult.NOT_FOUND) {
            error(sender, "No region named <aqua><id></aqua>.", Placeholder.unparsed("id", region.getId()));
            return;
        }
        if (result == EditResult.CANCELLED) {
            return;
        }
        success(sender, (add ? "Added everyone in <aqua><group></aqua> to " : "Removed <aqua><group></aqua> from ")
                + (role == RegionMembershipChangeEvent.Role.OWNER ? "owners" : "members") + " of <aqua><id></aqua>.",
            Placeholder.unparsed("group", name),
            Placeholder.unparsed("id", region.getId()));
    }

    /**
     * The server sends a player at most 1,000 suggestions, and Brigadier drops one that is already
     * typed in full, so one more than that covers every answer.
     */
    private static final int MAX_ID_SUGGESTIONS = 1001;

    /**
     * The first ids that start with what has been typed, in the order Brigadier sorts them. A
     * completion request arrives on every keystroke and most ids share a prefix, so handing over every
     * match had Brigadier sort nearly the whole world per key pressed, only for the server to cut the
     * answer to its first thousand.
     */
    @Suggestions("region-ids")
    public List<String> suggestRegionIds(final SuggestionContext ctx, final String input) {
        if (!(ctx.sender() instanceof Player player)) return List.of();

        final RegionManager regionManager = container.get(player.getWorld());
        if (regionManager.isLocked()) return List.of();

        final List<ProtectedRegion> regions = regionManager.uwgRegionsById();
        int at = 0;
        int end = regions.size();
        while (at < end) {
            final int mid = (at + end) >>> 1;
            if (regions.get(mid).getId().compareToIgnoreCase(input) < 0) {
                at = mid + 1;
            } else {
                end = mid;
            }
        }

        final String prefix = input.toLowerCase(Locale.ROOT);
        final List<String> ids = new ArrayList<>();
        for (int n = regions.size(); at < n && ids.size() < MAX_ID_SUGGESTIONS; at++) {
            final String id = regions.get(at).getId();
            if (id.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                ids.add(id);
            } else if (id.substring(0, Math.min(id.length(), input.length())).compareToIgnoreCase(input) != 0) {
                break;
            }
        }
        return ids;
    }

    /**
     * Completes the region after the last {@code >}, keeping what came before, so
     * {@code shop>spa} offers {@code shop>spawn}. After {@code -w} it completes the world, again
     * keeping the line before it, since the greedy argument is completed as a whole. Nothing else
     * once a space is typed.
     */
    @Suggestions("priority-args")
    public List<String> suggestPriorityArgs(final SuggestionContext ctx, final String input) {
        final int space = input.lastIndexOf(' ');
        if (space >= 0) {
            final String head = input.substring(0, space + 1);
            final String[] typed = head.trim().split("\\s+");
            final String previous = typed[typed.length - 1];
            if (!previous.equals("-w") && !previous.equals("--world")) return List.of();
            final String partial = input.substring(space + 1).toLowerCase(Locale.ROOT);
            final List<String> worlds = new ArrayList<>();
            for (final World world : Bukkit.getWorlds()) {
                if (world.getName().toLowerCase(Locale.ROOT).startsWith(partial)) {
                    worlds.add(head + world.getName());
                }
            }
            return worlds;
        }
        final int split = input.lastIndexOf('>');
        final String before = input.substring(0, split + 1);
        final List<String> ids = suggestRegionIds(ctx, input.substring(split + 1));
        final List<String> out = new ArrayList<>(ids.size());
        for (final String id : ids) {
            out.add(before + id);
        }
        return out;
    }

    @Suggestions("flags")
    public List<String> suggestFlags(final SuggestionContext ctx, final String input) {
        final String prefix = input.toLowerCase(Locale.ROOT);
        final List<String> names = new ArrayList<>();
        for (final Flag<?> flag : Flags.all()) {
            if (flag.getName().startsWith(prefix)) {
                names.add(flag.getName());
            }
        }
        return names;
    }

    @Suggestions("players")
    public List<String> suggestPlayers(final SuggestionContext ctx, final String input) {
        final String prefix = input.toLowerCase(Locale.ROOT);
        final List<String> names = new ArrayList<>();
        for (final Player online : plugin.getServer().getOnlinePlayers()) {
            final String name = online.getName();
            if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * Value suggestions for {@code /uwg flag}: the region's current value first, so editing a list means appending rather than retyping it,
     * then, for list flags, completions for the entry being typed after the last comma, then examples.
     */
    @Suggestions("flag-values")
    public List<String> suggestFlagValues(final SuggestionContext ctx, final String input) {
        final Flag<?> flag = Flags.get(ctx.getOrDefault("flag", ""));
        if (flag == null) return List.of();

        final List<String> suggestions = new ArrayList<>();
        final boolean list = flag instanceof MaterialSetFlag || flag instanceof EntityTypeSetFlag
            || flag instanceof StringSetFlag || flag instanceof PotionEffectSetFlag;
        final String current = currentValue(ctx, flag);
        if (current != null) {
            suggestions.add(current);
            if (list) {
                suggestions.add(current + ",");
            }
        }
        if (flag instanceof MaterialSetFlag) {
            completeEntry(input, MATERIAL_NAMES, suggestions);
        } else if (flag instanceof EntityTypeSetFlag) {
            completeEntry(input, ENTITY_NAMES, suggestions);
        } else if (flag instanceof PotionEffectSetFlag) {
            completeEntry(input, effectNames(), suggestions);
        }
        suggestions.addAll(exampleValues(flag));
        return suggestions;
    }

    /**
     * {@code flag}'s value on the region named in the command, written the way the command accepts
     * it, or {@code null} when the region does not set it.
     */
    private @Nullable String currentValue(final SuggestionContext ctx, final Flag<?> flag) {
        if (!(ctx.sender() instanceof Player player)) {
            return null;
        }
        final ProtectedRegion region = container.get(player.getWorld()).getRegion(ctx.getOrDefault("id", ""));
        final Object value = region == null ? null : region.getFlags().get(flag);
        return value == null ? null : inputOf(flag, value);
    }

    /**
     * A region's stored value for {@code flag} is always that flag's own type, so the cast holds.
     */
    @SuppressWarnings("unchecked")
    private static String inputOf(final Flag<?> flag, final Object value) {
        return ((Flag<Object>) flag).toInput(value);
    }

    /**
     * Completes the entry after the last comma in {@code input} against {@code names}, keeping
     * everything before it exactly as typed, so {@code DIRT,GRASS_BLOCK,STO} offers
     * {@code DIRT,GRASS_BLOCK,STONE} and {@code DIRT, STO} offers {@code DIRT, STONE}.
     */
    private static void completeEntry(final String input, final List<String> names, final List<String> into) {
        int start = input.lastIndexOf(',') + 1;
        while (start < input.length() && input.charAt(start) == ' ') start++;
        final String before = input.substring(0, start);
        final String typed = input.substring(start).trim();
        int added = 0;
        for (final String name : names) {
            if (name.regionMatches(true, 0, typed, 0, typed.length())) {
                into.add(before + name);
                if (++added == MAX_ENTRY_COMPLETIONS) {
                    return;
                }
            }
        }
    }

    /**
     * Where a flag has no closed set of values, the suggestion is a shaped example rather than
     * nothing, so the expected format is discoverable from the command line instead of only from the
     * menu's "Accepts:" line.
     */
    private static List<String> exampleValues(final Flag<?> flag) {
        final List<String> declared = flag.getValueSuggestions();
        if (!declared.isEmpty()) return declared;

        if (flag instanceof StateFlag) return List.of("allow", "deny");
        if (flag instanceof BooleanFlag) return List.of("true", "false");
        if (flag == Flags.GAME_MODE) return List.of("survival", "creative", "adventure", "spectator");
        if (flag instanceof StringSetFlag) return List.of("home,tp,spawn");
        if (flag instanceof PotionEffectSetFlag) return List.of("SPEED:1,NIGHT_VISION");
        if (flag instanceof MaterialSetFlag) return List.of("DIAMOND_SWORD,BOW");
        if (flag instanceof IntegerFlag || flag instanceof DoubleFlag) return List.of("1");
        if (flag == Flags.TELEPORT || flag == Flags.TELEPORT_ON_ENTRY || flag == Flags.TELEPORT_ON_EXIT
            || flag == Flags.RESPAWN_LOCATION || flag == Flags.JOIN_LOCATION) {
            return List.of("world,0,64,0");
        }

        return List.of();
    }

    /**
     * Cap on list-entry completions per keystroke. A single letter matches hundreds of materials,
     * and the client only shows a screenful anyway.
     */
    private static final int MAX_ENTRY_COMPLETIONS = 64;

    private static final List<String> MATERIAL_NAMES = materialNames();
    private static final List<String> ENTITY_NAMES = entityNames();

    private static volatile @Nullable List<String> effectNames;

    /**
     * Built on first use rather than at class load, as the effect registry is data-driven.
     */
    private static List<String> effectNames() {
        List<String> names = effectNames;
        if (names == null) {
            final List<String> built = new ArrayList<>();
            for (final org.bukkit.potion.PotionEffectType type : org.bukkit.Registry.EFFECT) {
                built.add(PotionEffectSetFlag.name(type));
            }
            built.sort(null);
            names = List.copyOf(built);
            effectNames = names;
        }
        return names;
    }

    private static List<String> materialNames() {
        final List<String> names = new ArrayList<>();
        for (final org.bukkit.Material material : org.bukkit.Material.values()) {
            if (!material.isLegacy()) {
                names.add(material.name());
            }
        }
        return List.copyOf(names);
    }

    private static List<String> entityNames() {
        final List<String> names = new ArrayList<>();
        for (final org.bukkit.entity.EntityType type : org.bukkit.entity.EntityType.values()) {
            if (type != org.bukkit.entity.EntityType.UNKNOWN) {
                names.add(type.getKey().getKey());
            }
        }
        names.sort(null);
        return List.copyOf(names);
    }

    /**
     * Stores a value parsed from a {@code Flag<?>}, whose type the command line cannot know. The
     * parse came from that same flag, so the cast holds. {@code group} of {@code null} keeps the
     * group the flag already had.
     */
    @SuppressWarnings("unchecked")
    private static EditResult storeFlag(
        final RegionEditor editor, final ProtectedRegion region, final Flag<?> flag, final Object value,
        final @Nullable RegionGroup group, final CommandSender actor
    ) {
        final Flag<Object> typed = (Flag<Object>) flag;
        return group == null
            ? editor.setFlag(region, typed, value, actor)
            : editor.setFlag(region, typed, value, group, actor);
    }

    @Suggestions("worlds")
    public List<String> suggestWorlds(final SuggestionContext ctx, final String input) {
        final List<String> names = new ArrayList<>();
        for (final World world : Bukkit.getWorlds()) {
            names.add(world.getName());
        }
        return names;
    }

    /**
     * The world a command acts on: the one named with {@code -w}, otherwise the one the player is
     * in. The console has no world of its own, so it has to name one.
     */
    private @Nullable World worldFor(final CommandSender sender, final @Nullable String worldName) {
        if (worldName != null) {
            final World world = Bukkit.getWorld(worldName);
            if (world == null) {
                error(sender, "No world named <aqua><world></aqua>.", Placeholder.unparsed("world", worldName));
            }
            return world;
        }
        if (sender instanceof Player player) {
            return player.getWorld();
        }
        error(sender, "Name the world from the console, like <aqua>-w world</aqua> at the end.");
        return null;
    }

    /**
     * The editor for {@link #worldFor}'s world, reporting why there is none the same way
     * {@link #managerIn} does.
     */
    private @Nullable RegionEditor editorFor(final CommandSender sender, final @Nullable String worldName) {
        final World world = worldFor(sender, worldName);
        if (world == null) return null;

        final RegionManager regionManager = managerIn(sender, world);
        return regionManager == null ? null : new RegionEditorImpl(world, regionManager);
    }

    private @Nullable RegionManager managerFor(final CommandSender sender, final @Nullable String worldName) {
        final World world = worldFor(sender, worldName);
        return world == null ? null : managerIn(sender, world);
    }

    private @Nullable RegionManager managerIn(final CommandSender sender, final World world) {
        final RegionManager regionManager = container.get(world);
        if (container.isLockedUntilRestart()) {
            error(sender, NOT_STARTED);
            return null;
        }
        if (regionManager.isLocked()) {
            error(sender, Messages.WORLD_LOCKED, Placeholder.unparsed("world", world.getName()));
            return null;
        }
        return regionManager;
    }

    private @Nullable Player asPlayer(final CommandSender sender) {
        if (sender instanceof Player player) return player;

        error(sender, "Only players can use this command.");
        return null;
    }

    /**
     * The three senders take resolvers rather than an interpolated string on purpose: ids, flag
     * names and flag values all arrive from the command line, and pasting them into a MiniMessage
     * template would let the sender's own input open tags in the reply. {@code <id>} and friends in
     * the templates below are placeholders filled by {@link Placeholder#unparsed}, never markup.
     */
    private static void error(final CommandSender sender, final String message, final TagResolver... resolvers) {
        sender.sendMessage(Messages.format("<red>" + message, resolvers));
    }

    private static void success(final CommandSender sender, final String message, final TagResolver... resolvers) {
        sender.sendMessage(Messages.format("<green>" + message, resolvers));
    }

    private static void note(final CommandSender sender, final String message, final TagResolver... resolvers) {
        sender.sendMessage(Messages.format("<gray>" + message, resolvers));
    }
}
