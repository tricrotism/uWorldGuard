package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.config.ConfigFile;
import com.tricrotism.uworldguard.config.SettingReader;
import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.flags.State;
import com.tricrotism.uworldguard.flags.StateFlag;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Converts a {@link RegionManager} to and from a YAML text document. Shared by every
 * storage backend: {@link YamlRegionStore} writes the document to a file, and a SQL backend
 * stores the same document per world — so the region format is defined in exactly one place.
 */
@NullMarked
public final class RegionSerializer {

    /**
     * Path separator for the region document. Bukkit's default is {@code .}, which it splits paths
     * on — so a region id containing one would be written as a nested section and read back as a
     * different, geometry-less region. Ids are validated on the way in, but the document is also
     * hand-editable and takes imports from WorldGuard, so the format itself refuses to split: no
     * character here can appear in a YAML key.
     */
    static final char SEPARATOR = (char) 0;
    private static final int MOST_SHOWN = 40;

    /**
     * A parent link that cannot be honored is dropped rather than failing the world's load, so the
     * regions that are fine still protect. Dropping it silently is what makes that dangerous: the
     * child then inherits none of the parent's flags, which reads in game as protection that stopped
     * working, with nothing anywhere saying why.
     */
    private static final Logger LOG = Logger.getLogger("uWorldGuard");

    /**
     * The document, written out directly rather than built as Bukkit sections for SnakeYAML to dump.
     * A value only a YAML library can write, which only another plugin's flag can hold, sends the
     * whole document down the SnakeYAML path.
     */
    public String toYaml(final RegionManager manager) {
        final String text = streamed(manager);
        return text != null ? text : toYamlTree(manager);
    }

    /**
     * A document with only this region in it. Two regions that say the same give the same text, whatever
     * order their flags and members were added in.
     */
    public String toYaml(final ProtectedRegion region) {
        final List<ProtectedRegion> single = List.of(region);
        final String text = streamed(single, true);
        return text != null ? text : toYamlTree(single);
    }

    /**
     * Reads what {@link #toYaml(ProtectedRegion)} wrote.
     *
     * @param id     the region's id, in any case
     * @param parent the parent the document names, or {@code null}
     * @return the region, in no world and without a parent
     * @throws InvalidConfigurationException also when the document does not hold that region
     */
    public ProtectedRegion readSingle(final String text, final String id, final @Nullable String parent)
        throws InvalidConfigurationException {
        final RegionManager alone = new RegionManager();
        if (parent != null) {
            final BlockVector3 anywhere = BlockVector3.at(0, 0, 0);
            alone.addRegion(new ProtectedCuboidRegion(parent, anywhere, anywhere));
        }
        fromYaml(text, alone);
        final ProtectedRegion region = alone.removeRegion(id);
        if (region == null) {
            throw new InvalidConfigurationException("it holds no region '" + id + "'");
        }
        return region;
    }

    /**
     * The document as {@link #toYaml} streams it, or {@code null} when a value needs a YAML library.
     */
    @Nullable String streamed(final RegionManager manager) {
        return streamed(manager.getRegions(), false);
    }

    private @Nullable String streamed(final Collection<ProtectedRegion> regions, final boolean sorted) {
        final StringBuilder out = new StringBuilder(64 + regions.size() * 320);
        out.append("regions:");
        int written = 0;
        try {
            for (final ProtectedRegion region : regions) {
                key(out, 2, region.getId());
                writeRegion(out, region, 4, sorted);
                written++;
            }
        } catch (final Unwritable e) {
            return null;
        }
        return out.append(written == 0 ? " {}\n" : "\n").toString();
    }

    /**
     * A value the streamed writer leaves to a YAML library.
     */
    private static final class Unwritable extends RuntimeException {
        Unwritable() {
            super(null, null, false, false);
        }
    }

    private static <T> Map<Flag<?>, T> byName(final Map<Flag<?>, T> flags) {
        final Map<Flag<?>, T> sorted = new TreeMap<>(Comparator.comparing(flag -> flag.getName()));
        sorted.putAll(flags);
        return sorted;
    }

    private void writeRegion(
        final StringBuilder out, final ProtectedRegion region, final int indent, final boolean sorted
    ) {
        writeShape(out, region, indent);
        key(out, indent, "priority").append(' ').append(region.getPriority());
        final ProtectedRegion parent = region.getParent();
        if (parent != null) {
            key(out, indent, "parent").append(' ');
            string(out, parent.getId());
        }
        key(out, indent, "owners");
        writeDomain(out, region.getOwners(), indent + 2, sorted);
        key(out, indent, "members");
        writeDomain(out, region.getMembers(), indent + 2, sorted);
        key(out, indent, "flags");
        final Map<String, Object> unresolved = sorted ? new TreeMap<>(region.getUnresolvedFlags()) : region.getUnresolvedFlags();
        final Map<Flag<?>, Object> flags = sorted ? byName(region.getFlags()) : region.getFlags();
        final Map<Flag<?>, RegionGroup> groups = sorted ? byName(region.getFlagGroups()) : region.getFlagGroups();
        if (unresolved.isEmpty() && flags.isEmpty() && groups.isEmpty()) {
            out.append(" {}");
            return;
        }
        for (final Map.Entry<String, Object> e : unresolved.entrySet()) {
            final Flag<?> named = Flags.get(e.getKey());
            if (named != null && flags.containsKey(named)) {
                throw new Unwritable();
            }
            key(out, indent + 2, e.getKey());
            value(out, e.getValue(), indent + 2);
        }
        for (final Map.Entry<Flag<?>, Object> e : flags.entrySet()) {
            key(out, indent + 2, e.getKey().getName());
            value(out, marshal(e.getKey(), e.getValue()), indent + 2);
        }
        for (final Map.Entry<Flag<?>, RegionGroup> e : groups.entrySet()) {
            key(out, indent + 2, e.getKey().getName() + "-group").append(' ');
            string(out, e.getValue().serialized());
        }
    }

    private void writeShape(final StringBuilder out, final ProtectedRegion region, final int indent) {
        key(out, indent, "type").append(' ').append(region.getType().name().toLowerCase(Locale.ROOT));
        switch (region) {
            case ProtectedCuboidRegion c -> {
                vec(out, indent, "min", c.getMinimumPoint());
                vec(out, indent, "max", c.getMaximumPoint());
            }
            case ProtectedPolygonRegion p -> {
                key(out, indent, "points");
                if (p.getPoints().isEmpty()) {
                    out.append(" []");
                }
                for (final BlockVector3 v : p.getPoints()) {
                    item(out, indent).append(v.x()).append(',').append(v.z());
                }
                key(out, indent, "min-y").append(' ').append(p.getMinimumPoint().y());
                key(out, indent, "max-y").append(' ').append(p.getMaximumPoint().y());
            }
            case ProtectedCylinderRegion cy -> {
                final BlockVector3 min = cy.getMinimumPoint();
                final BlockVector3 max = cy.getMaximumPoint();
                key(out, indent, "center-x").append(' ').append((min.x() + max.x()) / 2);
                key(out, indent, "center-z").append(' ').append((min.z() + max.z()) / 2);
                key(out, indent, "radius-x").append(' ').append((max.x() - min.x()) / 2);
                key(out, indent, "radius-z").append(' ').append((max.z() - min.z()) / 2);
                key(out, indent, "min-y").append(' ').append(min.y());
                key(out, indent, "max-y").append(' ').append(max.y());
            }
            case ProtectedSphereRegion s -> {
                final BlockVector3 min = s.getMinimumPoint();
                final BlockVector3 max = s.getMaximumPoint();
                key(out, indent, "center-x").append(' ').append((min.x() + max.x()) / 2);
                key(out, indent, "center-y").append(' ').append((min.y() + max.y()) / 2);
                key(out, indent, "center-z").append(' ').append((min.z() + max.z()) / 2);
                key(out, indent, "radius-x").append(' ').append((max.x() - min.x()) / 2);
                key(out, indent, "radius-y").append(' ').append((max.y() - min.y()) / 2);
                key(out, indent, "radius-z").append(' ').append((max.z() - min.z()) / 2);
            }
            case ProtectedPolyhedronRegion p -> {
                key(out, indent, "points");
                if (p.getPoints().isEmpty()) {
                    out.append(" []");
                }
                for (final BlockVector3 v : p.getPoints()) {
                    item(out, indent).append(v.x()).append(',').append(v.y()).append(',').append(v.z());
                }
            }
            case ProtectedCompositeRegion c -> {
                key(out, indent, "parts");
                shapes(out, c.getParts(), indent + 2);
            }
            case ProtectedCarvedRegion c -> {
                key(out, indent, "solid");
                writeShape(out, c.getSolid(), indent + 2);
                key(out, indent, "holes");
                shapes(out, c.getHoles(), indent + 2);
            }
            default -> { /* global has no geometry */ }
        }
    }

    private void shapes(final StringBuilder out, final Map<String, ? extends ProtectedRegion> shapes, final int indent) {
        if (shapes.isEmpty()) {
            out.append(" {}");
            return;
        }
        for (final Map.Entry<String, ? extends ProtectedRegion> e : shapes.entrySet()) {
            key(out, indent, e.getKey());
            writeShape(out, e.getValue(), indent + 2);
        }
    }

    private static void vec(final StringBuilder out, final int indent, final String key, final BlockVector3 v) {
        key(out, indent, key);
        item(out, indent).append(v.x());
        item(out, indent).append(v.y());
        item(out, indent).append(v.z());
    }

    private static void writeDomain(
        final StringBuilder out, final DefaultDomain domain, final int indent, final boolean sorted
    ) {
        key(out, indent, "players");
        final Set<UUID> players = sorted ? new TreeSet<>(domain.getPlayers()) : domain.getPlayers();
        if (players.isEmpty()) {
            out.append(" []");
        }
        for (final UUID uuid : players) {
            item(out, indent).append(uuid);
        }
        key(out, indent, "groups");
        final Set<String> groups = sorted ? new TreeSet<>(domain.getGroups()) : domain.getGroups();
        if (groups.isEmpty()) {
            out.append(" []");
        }
        for (final String group : groups) {
            string(item(out, indent), group);
        }
    }

    private static StringBuilder key(final StringBuilder out, final int indent, final String name) {
        indent(out.append('\n'), indent);
        string(out, name);
        return out.append(':');
    }

    /**
     * A list item sits at its key's own indent, as Bukkit writes block lists.
     */
    private static StringBuilder item(final StringBuilder out, final int indent) {
        return indent(out.append('\n'), indent).append("- ");
    }

    private static StringBuilder indent(final StringBuilder out, final int indent) {
        for (int i = 0; i < indent; i++) {
            out.append(' ');
        }
        return out;
    }

    private static void value(final StringBuilder out, final @Nullable Object value, final int indent) {
        if (value instanceof Map<?, ?> map) {
            boolean any = false;
            for (final Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getValue() != null) {
                    key(out, indent + 2, String.valueOf(e.getKey()));
                    value(out, e.getValue(), indent + 2);
                    any = true;
                }
            }
            if (!any) {
                out.append(" {}");
            }
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                out.append(" []");
            }
            for (final Object element : list) {
                if (element == null || element instanceof Map || element instanceof Collection) {
                    throw new Unwritable();
                }
                scalar(item(out, indent), element);
            }
        } else if (value != null) {
            scalar(out.append(' '), value);
        } else {
            throw new Unwritable();
        }
    }

    private static void scalar(final StringBuilder out, final Object value) {
        if (value instanceof String s) {
            string(out, s);
        } else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            out.append(((Number) value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            final double d = ((Number) value).doubleValue();
            if (Double.isNaN(d)) {
                out.append(".NaN");
            } else if (Double.isInfinite(d)) {
                out.append(d > 0 ? ".inf" : "-.inf");
            } else {
                out.append(value);
            }
        } else if (value instanceof Boolean b) {
            out.append(b.booleanValue());
        } else {
            throw new Unwritable();
        }
    }

    /**
     * Writes {@code s} plain when it cannot read back as anything else, double quoted otherwise.
     */
    private static void string(final StringBuilder out, final String s) {
        if (plainSafe(s)) {
            out.append(s);
            return;
        }
        out.append('"');
        for (int i = 0, n = s.length(); i < n; i++) {
            final char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                case '\r' -> out.append("\\r");
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                        out.append(c).append(s.charAt(++i));
                    } else if (unprintable(c)) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /**
     * Characters SnakeYAML refuses to read raw, which would fail the whole document on the next load:
     * the C0 and C1 controls, the line and paragraph separators, the byte order mark, the two
     * non-characters and a surrogate without its pair.
     */
    static boolean unprintable(final char c) {
        return c < 0x20 || c >= 0x7F && c <= 0x9F || c == 0x2028 || c == 0x2029 || c == 0xFEFF
            || c >= 0xFFFE || Character.isSurrogate(c);
    }

    static boolean plainSafe(final String s) {
        final int n = s.length();
        if (n == 0) {
            return false;
        }
        final char first = s.charAt(0);
        if (!(first >= 'a' && first <= 'z' || first >= 'A' && first <= 'Z' || first == '<' || first == '_')) {
            return false;
        }
        // << is YAML 1.1's merge key
        if (first == '<' && n > 1 && s.charAt(1) == '<') {
            return false;
        }
        if (s.charAt(n - 1) == ' ') {
            return false;
        }
        for (int i = 1; i < n; i++) {
            final char c = s.charAt(i);
            if (c < 0x20 || c > 0x7E || c == ':' || c == '#' || c == '"' || c == '\'' || c == ','
                || c == '[' || c == ']' || c == '{' || c == '}' || c == '\\') {
                return false;
            }
        }
        return !YAML_WORDS.contains(s.toLowerCase(Locale.ROOT));
    }

    /**
     * Plain words YAML 1.1 reads as a boolean or null, in lower case.
     */
    private static final Set<String> YAML_WORDS = Set.of("y", "n", "yes", "no", "true", "false", "on", "off", "null");

    /**
     * The document built as Bukkit sections and dumped by SnakeYAML: what {@link #toYaml} falls back
     * to, and what the streamed writer is checked against.
     */
    String toYamlTree(final RegionManager manager) {
        return toYamlTree(manager.getRegions());
    }

    private String toYamlTree(final Collection<ProtectedRegion> regions) {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator(SEPARATOR);
        final ConfigurationSection root = yaml.createSection("regions");
        for (final ProtectedRegion region : regions) {
            writeRegion(root.createSection(region.getId()), region);
        }
        return yaml.saveToString();
    }

    /**
     * Loads a document into {@code manager}. {@link RegionReader} reads what {@link #streamed} wrote,
     * at a fraction of the time and memory. A document it refuses, such as a hand-edited one, has not
     * touched {@code manager} and goes through SnakeYAML whole.
     *
     * <p>{@link #toYaml} always writes a {@code regions} section, an empty one for a world without
     * regions, and never an empty region. A document without them is damaged, and reading it as a world
     * without those regions would leave it unprotected and then save it that way.
     *
     * @throws InvalidConfigurationException when the text is not YAML, is not complete or holds a
     *     malformed region, in which case {@code manager} may hold the regions before it
     */
    public void fromYaml(final String text, final RegionManager manager) throws InvalidConfigurationException {
        fromYaml(text, 0, manager);
    }

    /**
     * @param linesBefore how many lines of its file come before {@code text}, so that a refusal names the
     *                    line an editor shows
     */
    void fromYaml(final String text, final int linesBefore, final RegionManager manager) throws InvalidConfigurationException {
        if (!fromStreamed(text, manager)) {
            fromYamlTree("\n".repeat(linesBefore) + text, manager);
        }
    }

    /**
     * @return whether the document was loaded; {@code false} leaves {@code manager} untouched
     */
    boolean fromStreamed(final String text, final RegionManager manager) {
        final Map<String, RegionReader.Stored> regions = RegionReader.read(text);
        if (regions == null) {
            return false;
        }
        final Load load = new Load(manager);
        regions.forEach((id, stored) ->
            load.add(id, stored.region(), stored.parent(), stored.flags().keySet(), stored.flags()::get));
        load.finish();
        return true;
    }

    /**
     * The document read as Bukkit sections by SnakeYAML: what {@link #fromYaml} falls back to, and
     * what {@link RegionReader} is checked against.
     */
    void fromYamlTree(final String text, final RegionManager manager) throws InvalidConfigurationException {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator(SEPARATOR);
        try {
            yaml.loadFromString(text);
        } catch (final InvalidConfigurationException | RuntimeException e) {
            throw new InvalidConfigurationException(ConfigFile.explain(e, text), e);
        }
        RegionNames.check(text);
        final ConfigurationSection root = yaml.getConfigurationSection("regions");
        if (root == null) {
            if (RegionNames.saysNone(text)) {
                return;
            }
            throw new InvalidConfigurationException("it holds nothing under 'regions:', so its regions may have been"
                + " lost. If the world is meant to have none, write 'regions: {}' instead");
        }

        final Load load = new Load(manager);
        for (final String id : root.getKeys(false)) {
            final ConfigurationSection sec = root.getConfigurationSection(id);
            if (sec == null) {
                throw new InvalidConfigurationException("region '" + id + "' in line " + RegionNames.lineOf(id, text)
                    + " has no content");
            }
            if (manager.hasRegion(id)) {
                throw RegionNames.regionTwice(id, "");
            }

            final ProtectedRegion region;
            try {
                region = readRegion(id, sec);
            } catch (final RuntimeException e) {
                throw new InvalidConfigurationException("region '" + id + "' in line " + RegionNames.lineOf(id, text)
                    + " cannot be read: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
            }
            final Object priority = sec.get("priority");
            final Integer level = priority == null ? Integer.valueOf(0) : SettingReader.wholeNumber(priority);
            if (level == null) {
                load.unclear(id, "priority", priority, "0 is used");
            }
            region.setPriority(level == null ? 0 : level);
            readDomain(sec.get("owners"), region.getOwners(), id, "owners", load);
            readDomain(sec.get("members"), region.getMembers(), id, "members", load);
            final ConfigurationSection flags = sec.getConfigurationSection("flags");
            if (flags == null && !isEmpty(sec.get("flags"))) {
                throw new InvalidConfigurationException("region '" + id + "' in line " + RegionNames.lineOf(id, text)
                    + " has something else than flags under 'flags:', so all of them would be lost");
            }
            load.add(id, region, sec.getString("parent"),
                flags == null ? Set.of() : flags.getKeys(false), key -> flags == null ? null : flags.get(key));
        }
        load.finish();
    }

    /**
     * One document going into a manager. Both ways of reading a document end here, so flags, parents
     * and what is logged about them cannot differ between the two.
     */
    private static final class Load {

        private final RegionManager manager;
        private final Map<String, String> parents = new HashMap<>();
        private final Map<String, Integer> droppedFlags = new TreeMap<>();
        private final Map<String, Integer> unresolvedFlags = new TreeMap<>();
        private final List<String> notes = new ArrayList<>();

        Load(final RegionManager manager) {
            this.manager = manager;
        }

        /**
         * @param instead what is used, as the rest of a sentence
         */
        void unclear(final String region, final String what, final @Nullable Object value, final String instead) {
            final String text = value instanceof ConfigurationSection || value instanceof Collection<?> ? "a list or section"
                : "'" + value + "'";
            notes.add(what + " of region '" + region + "' is " + (text.length() <= MOST_SHOWN ? text : "too long to show")
                + ", " + instead);
        }

        void add(
            final String id, final ProtectedRegion region, final @Nullable String parent,
            final Set<String> flags, final Function<String, @Nullable Object> values
        ) {
            readFlags(flags, values, region, this);
            if (parent != null) {
                parents.put(id.toLowerCase(Locale.ROOT), parent);
            }
            manager.addRegion(region);
        }

        /**
         * Links parents, which may come later in the document than their children, and reports what
         * could not be kept.
         */
        void finish() {
            for (final Map.Entry<String, String> entry : parents.entrySet()) {
                final ProtectedRegion child = manager.getRegion(entry.getKey());
                if (child == null) {
                    continue;
                }
                final ProtectedRegion parent = manager.getRegion(entry.getValue());
                if (parent == null) {
                    LOG.warning("Region '" + entry.getKey() + "' names a parent that does not exist: '"
                        + entry.getValue() + "'. It inherits nothing until the parent is created or the"
                        + " name is corrected.");
                    continue;
                }
                try {
                    child.setParent(parent);
                } catch (final IllegalArgumentException e) {
                    LOG.warning("Region '" + entry.getKey() + "' cannot have '" + entry.getValue()
                        + "' as its parent: " + e.getMessage() + ". It inherits nothing until the loop is"
                        + " broken.");
                }
            }
            if (!droppedFlags.isEmpty()) {
                LOG.warning("Dropped " + droppedFlags.values().stream().mapToInt(Integer::intValue).sum()
                    + " stored flag value(s) this build cannot read: " + droppedFlags
                    + ". The next save writes those regions without them. Check before saving over it.");
            }
            if (!unresolvedFlags.isEmpty()) {
                LOG.info("Kept " + unresolvedFlags.values().stream().mapToInt(Integer::intValue).sum()
                    + " stored value(s) for flags no plugin has registered yet: " + unresolvedFlags
                    + ". They are saved unchanged and take effect when a plugin registers those flags.");
            }
            manager.uwgLoadNotes(notes);
            manager.clearDirty();
        }
    }

    /**
     * A shape this build does not know is treated as a malformed region rather than skipped. Skipping
     * it read as an empty line: the region simply was not there, and because the file is rewritten
     * from what loaded, the next autosave erased it. Failing the world's load instead locks the world
     * and leaves the stored file alone.
     */
    private ProtectedRegion readRegion(final String id, final ConfigurationSection sec) {
        final String type = sec.getString("type", "cuboid");
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "cuboid" -> new ProtectedCuboidRegion(id, readVec(sec, "min"), readVec(sec, "max"));
            case "polygon" -> new ProtectedPolygonRegion(id, readPoints(sec), number(sec, "min-y"), number(sec, "max-y"));
            case "cylinder" -> new ProtectedCylinderRegion(id,
                number(sec, "center-x"), number(sec, "center-z"),
                number(sec, "radius-x"), number(sec, "radius-z"),
                number(sec, "min-y"), number(sec, "max-y"));
            case "sphere" -> new ProtectedSphereRegion(id,
                number(sec, "center-x"), number(sec, "center-y"), number(sec, "center-z"),
                number(sec, "radius-x"), number(sec, "radius-y"), number(sec, "radius-z"));
            case "global" -> new GlobalProtectedRegion();
            case "polyhedron" -> new ProtectedPolyhedronRegion(id, readPoints3(sec));
            case "composite" -> new ProtectedCompositeRegion(id, readShapes(sec, "parts"));
            case "carved" ->
                new ProtectedCarvedRegion(id, readRegion("solid", section(sec, "solid")), readShapes(sec, "holes"));
            default -> throw new IllegalArgumentException("unknown region type '" + type + "'");
        };
    }

    /**
     * One that cannot be read refuses the region. Taken for 0 it would give the region another shape.
     */
    private static int number(final ConfigurationSection sec, final String key) {
        final Object value = sec.get(key);
        if (value == null) {
            return 0;
        }
        final Integer number = SettingReader.wholeNumber(value);
        if (number == null) {
            throw new IllegalArgumentException("'" + key + "' has to be a whole number");
        }
        return number;
    }

    private static boolean isEmpty(final @Nullable Object value) {
        return value == null || value instanceof final Collection<?> list && list.isEmpty() || value.toString().isBlank();
    }

    private Map<String, ProtectedRegion> readShapes(final ConfigurationSection sec, final String key) {
        final ConfigurationSection shapes = section(sec, key);
        final Map<String, ProtectedRegion> out = new LinkedHashMap<>();
        for (final String name : shapes.getKeys(false)) {
            out.put(name, readRegion(name, section(shapes, name)));
        }
        return out;
    }

    private static ConfigurationSection section(final ConfigurationSection sec, final String key) {
        final ConfigurationSection child = sec.getConfigurationSection(key);
        if (child == null) {
            throw new IllegalArgumentException("missing '" + key + "' section");
        }
        return child;
    }

    private void writeRegion(final ConfigurationSection sec, final ProtectedRegion region) {
        writeShape(sec, region);
        sec.set("priority", region.getPriority());
        final ProtectedRegion parent = region.getParent();
        if (parent != null) {
            sec.set("parent", parent.getId());
        }

        writeDomain(sec.createSection("owners"), region.getOwners());
        writeDomain(sec.createSection("members"), region.getMembers());
        final ConfigurationSection flagSec = sec.createSection("flags");
        for (final Map.Entry<String, Object> e : region.getUnresolvedFlags().entrySet()) {
            flagSec.set(e.getKey(), e.getValue());
        }
        for (final Map.Entry<Flag<?>, Object> e : region.getFlags().entrySet()) {
            flagSec.set(e.getKey().getName(), marshal(e.getKey(), e.getValue()));
        }
        for (final Map.Entry<Flag<?>, RegionGroup> e : region.getFlagGroups().entrySet()) {
            flagSec.set(e.getKey().getName() + "-group", e.getValue().serialized());
        }
    }

    /**
     * The type and geometry only, which is all a composite's part or a carved region's hole has.
     */
    private void writeShape(final ConfigurationSection sec, final ProtectedRegion region) {
        sec.set("type", region.getType().name().toLowerCase(Locale.ROOT));
        switch (region) {
            case ProtectedCuboidRegion c -> {
                writeVec(sec, "min", c.getMinimumPoint());
                writeVec(sec, "max", c.getMaximumPoint());
            }
            case ProtectedPolygonRegion p -> {
                final List<String> pts = new ArrayList<>();
                for (final BlockVector3 v : p.getPoints()) {
                    pts.add(v.x() + "," + v.z());
                }
                sec.set("points", pts);
                sec.set("min-y", p.getMinimumPoint().y());
                sec.set("max-y", p.getMaximumPoint().y());
            }
            case ProtectedCylinderRegion cy -> {
                final BlockVector3 min = cy.getMinimumPoint();
                final BlockVector3 max = cy.getMaximumPoint();
                sec.set("center-x", (min.x() + max.x()) / 2);
                sec.set("center-z", (min.z() + max.z()) / 2);
                sec.set("radius-x", (max.x() - min.x()) / 2);
                sec.set("radius-z", (max.z() - min.z()) / 2);
                sec.set("min-y", min.y());
                sec.set("max-y", max.y());
            }
            case ProtectedSphereRegion s -> {
                final BlockVector3 min = s.getMinimumPoint();
                final BlockVector3 max = s.getMaximumPoint();
                sec.set("center-x", (min.x() + max.x()) / 2);
                sec.set("center-y", (min.y() + max.y()) / 2);
                sec.set("center-z", (min.z() + max.z()) / 2);
                sec.set("radius-x", (max.x() - min.x()) / 2);
                sec.set("radius-y", (max.y() - min.y()) / 2);
                sec.set("radius-z", (max.z() - min.z()) / 2);
            }
            case ProtectedPolyhedronRegion p -> {
                final List<String> pts = new ArrayList<>();
                for (final BlockVector3 v : p.getPoints()) {
                    pts.add(v.x() + "," + v.y() + "," + v.z());
                }
                sec.set("points", pts);
            }
            case ProtectedCompositeRegion c -> {
                final ConfigurationSection parts = sec.createSection("parts");
                c.getParts().forEach((name, part) -> writeShape(parts.createSection(name), part));
            }
            case ProtectedCarvedRegion c -> {
                writeShape(sec.createSection("solid"), c.getSolid());
                final ConfigurationSection holes = sec.createSection("holes");
                c.getHoles().forEach((name, hole) -> writeShape(holes.createSection(name), hole));
            }
            default -> { /* global has no geometry */ }
        }
    }

    @SuppressWarnings("unchecked")
    private static Object marshal(final Flag<?> flag, final Object value) {
        return ((Flag<Object>) flag).marshal(value);
    }

    /**
     * A stored value detached from the document it was read from. A map-valued entry arrives as a
     * section that links back to its parent, so keeping it as-is would keep the whole parsed file in
     * memory for as long as the region lives.
     */
    private static Object plain(final Object raw) {
        if (!(raw instanceof ConfigurationSection section)) {
            return raw;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final String key : section.getKeys(false)) {
            final Object value = section.get(key);
            if (value != null) {
                out.put(key, plain(value));
            }
        }
        return out;
    }

    /**
     * A flag that allows or denies counts as deny when its value cannot be read, and an allow for a group
     * nobody can make out counts for nobody. Without the flag, the region would protect less than it says.
     *
     * @param values what is stored under each of {@code keys}
     * @param load   collects what could not be kept
     */
    private static void readFlags(
        final Set<String> keys, final Function<String, @Nullable Object> values, final ProtectedRegion region, final Load load
    ) {
        final Map<String, Integer> dropped = load.droppedFlags;
        final Map<String, Integer> unresolved = load.unresolvedFlags;
        Map<Flag<?>, Object> unclearGroups = Map.of();
        for (final String key : keys) {
            if (key.endsWith("-group")) {
                final Flag<?> flag = Flags.get(key.substring(0, key.length() - "-group".length()));
                final Object raw = values.apply(key);
                if (raw == null) {
                    continue;
                }
                if (flag == null) {
                    region.putUnresolvedFlag(key, plain(raw));
                    continue;
                }
                final RegionGroup group = RegionGroup.parse(String.valueOf(raw));
                if (group == null) {
                    if (unclearGroups.isEmpty()) {
                        unclearGroups = new LinkedHashMap<>();
                    }
                    unclearGroups.put(flag, raw);
                    continue;
                }
                region.setFlagGroup(flag, group);
                continue;
            }
            final Flag<?> flag = Flags.get(key);
            if (flag == null) {
                final Object raw = values.apply(key);
                if (raw != null) {
                    region.putUnresolvedFlag(key, plain(raw));
                    unresolved.merge(key, 1, Integer::sum);
                }
                continue;
            }
            if (applyFlag(region, flag, values.apply(key))) {
                continue;
            }
            if (flag instanceof final StateFlag state) {
                region.setFlag(state, State.DENY);
                load.unclear(region.getId(), "flag " + key, values.apply(key), "deny is used");
            } else if (flag == Flags.DISABLE_THROW) {
                region.setFlag(Flags.DISABLE_THROW, true);
                load.unclear(region.getId(), "flag " + key, values.apply(key), "true is used");
            } else {
                dropped.merge(key + " (unreadable value)", 1, Integer::sum);
                load.unclear(region.getId(), "flag " + key, values.apply(key), "the region does not set this flag");
            }
        }
        unclearGroups.forEach((flag, raw) -> {
            final boolean allows = region.getFlag(flag) == State.ALLOW;
            if (allows) {
                region.setFlagGroup(flag, RegionGroup.NONE);
            }
            load.unclear(region.getId(), "flag " + flag.getName() + "-group", raw,
                allows ? "the flag allows it to nobody" : "the flag counts for everybody");
        });
    }

    /**
     * @return whether the stored value was kept; {@code false} means the flag is now unset on this
     * region and the next save writes it out that way
     */
    private static <T> boolean applyFlag(
        final ProtectedRegion region, final Flag<T> flag, final @Nullable Object stored
    ) {
        if (stored == null) {
            return true;
        }
        final T value = flag.unmarshal(stored);
        if (value == null) {
            return false;
        }
        region.setFlag(flag, value);
        return true;
    }

    /**
     * Entries that are not UUIDs are dropped, and saying so is the point: the region is written back
     * from the domain this builds, so the next autosave persists the loss. Silently, an owner stops
     * owning their region and the only record that they ever did is gone one save cycle later.
     */
    private void readDomain(
        final @Nullable Object stored, final DefaultDomain domain, final String regionId, final String role, final Load load
    ) {
        final ConfigurationSection sec = stored instanceof final ConfigurationSection section ? section : null;
        for (final String raw : names(sec == null ? stored : sec.get("players"), regionId, role, load)) {
            try {
                domain.addPlayer(UUID.fromString(raw));
            } catch (final IllegalArgumentException _) {
                LOG.warning("Region '" + regionId + "' has an entry in its " + role
                    + " that is not a UUID: '" + raw + "'. It has been dropped, and the next save"
                    + " will write the region without it. Restore it from a backup if that player"
                    + " should still be listed.");
            }
        }
        for (final String group : names(sec == null ? null : sec.get("groups"), regionId, role, load)) {
            domain.addGroup(group);
        }
    }

    /**
     * A list, or one name without a list around it.
     */
    private static List<String> names(
        final @Nullable Object stored, final String regionId, final String role, final Load load
    ) {
        if (isEmpty(stored)) {
            return List.of();
        }
        final List<String> names = new ArrayList<>();
        for (final Object name : stored instanceof final Collection<?> list ? list : List.of(stored)) {
            if (name instanceof ConfigurationSection || name instanceof Map<?, ?> || name instanceof Collection<?>) {
                load.unclear(regionId, role, name, "it is left out");
            } else if (name != null) {
                names.add(name.toString());
            }
        }
        return names;
    }

    private void writeDomain(final ConfigurationSection sec, final DefaultDomain domain) {
        final List<String> players = new ArrayList<>();
        for (final UUID uuid : domain.getPlayers()) {
            players.add(uuid.toString());
        }
        sec.set("players", players);
        sec.set("groups", new ArrayList<>(domain.getGroups()));
    }

    private BlockVector3 readVec(final ConfigurationSection sec, final String key) {
        final List<Integer> v = sec.getIntegerList(key);
        if (v.size() < 3) {
            throw new IllegalArgumentException("'" + key + "' has to be three whole numbers");
        }
        return BlockVector3.at(v.get(0), v.get(1), v.get(2));
    }

    private void writeVec(final ConfigurationSection sec, final String key, final BlockVector3 v) {
        sec.set(key, List.of(v.x(), v.y(), v.z()));
    }

    private List<BlockVector3> readPoints3(final ConfigurationSection sec) {
        final List<BlockVector3> points = new ArrayList<>();
        for (final String raw : pointTexts(sec)) {
            final int[] point = readPoint(raw, 3);
            points.add(BlockVector3.at(point[0], point[1], point[2]));
        }
        return points;
    }

    /**
     * The points as text, one written as a list of its own included. None may be left out, as that gives
     * the region another shape.
     */
    private static List<String> pointTexts(final ConfigurationSection sec) {
        final List<String> points = new ArrayList<>();
        for (final Object point : sec.getList("points", List.of())) {
            points.add(point instanceof final Collection<?> axes
                ? axes.stream().map(String::valueOf).collect(Collectors.joining(",")) : String.valueOf(point));
        }
        return points;
    }

    private static int[] readPoint(final String raw, final int axes) {
        final String[] parts = raw.split(",");
        final int[] point = new int[axes];
        try {
            for (int i = 0; i < axes; i++) {
                point[i] = Integer.parseInt(parts[i].trim());
            }
        } catch (final NumberFormatException | ArrayIndexOutOfBoundsException e) {
            throw new IllegalArgumentException("the point '" + raw + "' has to be " + axes
                + " whole numbers with commas between them", e);
        }
        return point;
    }

    private List<BlockVector3> readPoints(final ConfigurationSection sec) {
        final List<BlockVector3> points = new ArrayList<>();
        final int y = number(sec, "min-y");
        for (final String raw : pointTexts(sec)) {
            final int[] point = readPoint(raw, 2);
            points.add(BlockVector3.at(point[0], y, point[1]));
        }
        return points;
    }
}
