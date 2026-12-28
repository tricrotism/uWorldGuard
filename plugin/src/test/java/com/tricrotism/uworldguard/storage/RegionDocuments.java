package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.flags.Flag;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.flags.RegionGroup;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.Nullable;

import java.util.*;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Random region documents, ways to damage them, and the comparison of the two ways to load one.
 */
final class RegionDocuments {

    private static final RegionSerializer SERIALIZER = new RegionSerializer();
    private static final List<String> LOGGED = new ArrayList<>();
    private static final Logger LOG = Logger.getLogger("uWorldGuard");

    /**
     * Strings YAML gives a meaning to, or that need quoting.
     */
    private static final String[] WORDS = {"plain", "two words", "a  b", "yes", "No", "null", "~", " lead", "trail ",
        "x: y", "x #y", "#", "-", "- a", "123", "-5", "1.5", "0x1F", "017", "1:30", "1_000", "2026-01-01", "1e5",
        ".inf", ".5", "=", "<<", "<", "<red>hi", "é ünï ✓", "日本", "😀", "a\nb", "\n", "a\tb", "\r\n", "\u0085",
        "\u2028", "\ufeff", "\ud800", "\udc00x", "\ufffe", "\u0001", "'q'", "\"q\"", "back\\slash", "\\n", "\\u0041",
        "&anchor", "*alias", "!tag", "%dir", "@at", "`tick", "?", "? a", "|", ">", "{a}", "[a]", "a, b", "a]", "true",
        "FALSE", "On", "y", "N", "_x", "a:b", "a:", "infinity", "NaN", "---", "...", "a - b", "a & b", "a*b", "a|b",
        "a>b", "a!b", "a%b", "a@b", "a`b", "a?b", "a=b", "k-group", "-group"};
    private static final Object[] FLAG_VALUES = {"deny", "allow", true, 3, 1.5, List.of("STONE", "DIRT"),
        List.of("DIRT:4", "ENDER_PEARL:1.5"), List.of("SPEED:1"), List.of("minecraft:zombie"), "x: y"};
    private static final String SOUP = " \n:-#\"'\\,[]{}&*!|>%@`~<=0123456789.eExyn_\t\r\u0085\u2028\ufeffé";

    private RegionDocuments() {}

    static void captureLogs() {
        LOG.setUseParentHandlers(false);
        LOG.addHandler(new Handler() {
            @Override
            public void publish(final LogRecord record) {
                LOGGED.add(record.getLevel() + " " + record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });
    }

    static void releaseLogs() {
        for (final Handler handler : LOG.getHandlers()) {
            LOG.removeHandler(handler);
        }
        LOG.setUseParentHandlers(true);
    }

    interface Body {
        void run() throws Exception;
    }

    static List<String> logged(final Body body) throws Exception {
        LOGGED.clear();
        captureLogs();
        try {
            body.run();
            return List.copyOf(LOGGED);
        } finally {
            releaseLogs();
        }
    }

    /**
     * Loads {@code text} both ways and fails on any difference. A refusal must leave the manager alone.
     *
     * @return whether {@link RegionReader} accepted the document
     */
    static boolean sameBothWays(final String label, final String text) {
        final RegionManager streamed = new RegionManager();
        LOGGED.clear();
        final boolean accepted = SERIALIZER.fromStreamed(text, streamed);
        final List<String> streamedLogs = List.copyOf(LOGGED);
        if (!accepted) {
            if (streamed.size() != 0 || streamed.clearDirty() || !streamedLogs.isEmpty()) {
                throw new AssertionError(label + ": refused after touching the manager\n" + text);
            }
            return false;
        }
        final RegionManager tree = new RegionManager();
        LOGGED.clear();
        try {
            SERIALIZER.fromYamlTree(text, tree);
        } catch (final Exception e) {
            throw new AssertionError(label + ": accepted a document SnakeYAML refuses\n" + text, e);
        }
        final List<String> expected = state(tree);
        final List<String> actual = state(streamed);
        expected.addAll(LOGGED);
        actual.addAll(streamedLogs);
        for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
            final String want = i < expected.size() ? expected.get(i) : "nothing";
            final String got = i < actual.size() ? actual.get(i) : "nothing";
            if (!want.equals(got)) {
                throw new AssertionError(label + "\n tree     " + want + "\n streamed " + got + "\n" + text);
            }
        }
        if (!SERIALIZER.toYaml(tree).equals(SERIALIZER.toYaml(streamed))) {
            throw new AssertionError(label + ": saves differ\n" + text);
        }
        return true;
    }

    /**
     * Everything about a loaded world, in order, value classes included.
     */
    static List<String> state(final RegionManager manager) {
        final List<String> out = new ArrayList<>();
        for (final ProtectedRegion region : manager.getRegions()) {
            final StringBuilder b = new StringBuilder(shape(region)).append(" priority ").append(region.getPriority())
                .append(" parent ").append(region.getParent() == null ? null : region.getParent().getId())
                .append(" children ").append(region.uwgHasChildren())
                .append(" held ").append(region.uwgOwner() == manager && manager.getRegion(region.getId()) == region)
                .append(" owners ").append(domain(region.getOwners()))
                .append(" members ").append(domain(region.getMembers()));
            region.getFlags().forEach((flag, value) -> b.append(' ').append(flag.getName()).append('=').append(value(value)));
            region.getFlagGroups().forEach((flag, group) -> b.append(' ').append(flag.getName()).append('@').append(group));
            out.add(b.append(" unresolved ").append(value(region.getUnresolvedFlags())).toString());
        }
        final StringBuilder used = new StringBuilder("used");
        for (final Flag<?> flag : Flags.all()) {
            if (manager.anyRegionUses(flag)) {
                used.append(' ').append(flag.getName());
            }
        }
        out.add(used.toString());
        out.add("size " + manager.size() + " dirty " + manager.clearDirty());
        return out;
    }

    private static String shape(final ProtectedRegion region) {
        final StringBuilder b = new StringBuilder(region.getClass().getSimpleName()).append(' ').append(region.getId())
            .append(region.getMinimumPoint()).append(region.getMaximumPoint());
        switch (region) {
            case ProtectedPolygonRegion p -> b.append(p.getPoints());
            case ProtectedPolyhedronRegion p -> b.append(p.getPoints());
            case ProtectedCompositeRegion c -> c.getParts().forEach((id, part) -> b.append('(').append(id).append(shape(part)).append(')'));
            case ProtectedCarvedRegion c -> {
                b.append(shape(c.getSolid()));
                c.getHoles().forEach((id, hole) -> b.append('(').append(id).append(shape(hole)).append(')'));
            }
            default -> {}
        }
        return b.toString();
    }

    private static String domain(final DefaultDomain domain) {
        return domain.getPlayers() + "/" + domain.getGroups();
    }

    private static String value(final @Nullable Object value) {
        final StringBuilder b = new StringBuilder(value == null ? "null" : value.getClass().getSimpleName());
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> b.append('{').append(value(k)).append('=').append(value(v)).append('}'));
        } else if (value instanceof Collection<?> all) {
            all.forEach(v -> b.append('[').append(value(v)).append(']'));
        } else {
            b.append(':').append(value);
        }
        return b.toString();
    }

    static ProtectedCuboidRegion cuboid(final String id, final int at) {
        return new ProtectedCuboidRegion(id, BlockVector3.at(at, 0, at), BlockVector3.at(at + 15, 255, at + 15));
    }

    /**
     * Sets {@code flag} from the first of the sample values it takes, starting at {@code from}.
     */
    @SuppressWarnings("unchecked")
    static boolean setAny(final ProtectedRegion region, final Flag<?> flag, final int from) {
        for (int i = 0; i < FLAG_VALUES.length; i++) {
            final Object value = flag.unmarshal(FLAG_VALUES[(from + i) % FLAG_VALUES.length]);
            if (value != null && !(value instanceof Collection<?> c && c.isEmpty()) && !(value instanceof Map<?, ?> m && m.isEmpty())) {
                region.setFlag((Flag<Object>) flag, value);
                return true;
            }
        }
        return false;
    }

    /**
     * A world of up to {@code most} regions, holding only what {@link RegionReader} is meant to accept.
     */
    static RegionManager random(final Random r, final int most) {
        final RegionManager manager = new RegionManager();
        final List<ProtectedRegion> made = new ArrayList<>();
        final List<Flag<?>> flags = Flags.all();
        for (int i = r.nextInt(most) + 1; i > 0; i--) {
            final ProtectedRegion region = r.nextInt(12) == 0
                ? new GlobalProtectedRegion() : shape(r, r.nextInt(5) == 0 ? word(r) : "Claim-" + i, 0);
            region.setPriority(r.nextInt(5) == 0 ? r.nextInt() : r.nextInt(20) - 10);
            for (int k = r.nextInt(4); k > 0; k--) {
                region.getOwners().addPlayer(new UUID(r.nextLong(), r.nextLong()));
            }
            for (int k = r.nextInt(3); k > 0; k--) {
                region.getMembers().addGroup(word(r));
            }
            for (int k = r.nextInt(6); k > 0; k--) {
                final Flag<?> flag = flags.get(r.nextInt(flags.size()));
                setAny(region, flag, r.nextInt(FLAG_VALUES.length));
                if (r.nextInt(3) == 0) {
                    region.setFlagGroup(flag, RegionGroup.values()[r.nextInt(RegionGroup.values().length)]);
                }
            }
            for (int k = r.nextInt(3); k > 0; k--) {
                region.putUnresolvedFlag(word(r), raw(r, 0));
            }
            manager.addRegion(region);
            made.add(region);
        }
        for (final ProtectedRegion region : made) {
            final ProtectedRegion parent = made.get(r.nextInt(made.size()));
            if (r.nextInt(3) == 0 && region.uwgOwner() == manager && parent.uwgOwner() == manager) {
                try {
                    region.setParent(parent);
                } catch (final IllegalArgumentException _) {
                    // the draw closed a loop, so this region goes without a parent
                }
            }
        }
        return manager;
    }

    private static ProtectedRegion shape(final Random r, final String id, final int depth) {
        final int a = r.nextInt(400) - 200;
        return switch (r.nextInt(depth > 1 ? 5 : 8)) {
            case 0 -> new ProtectedPolygonRegion(id, List.of(BlockVector3.at(a, 0, a), BlockVector3.at(a + 9, 0, a),
                BlockVector3.at(a, 0, a - 9)), r.nextInt(50) - 25, r.nextInt(300));
            case 1 -> new ProtectedCylinderRegion(id, a, -a, r.nextInt(9) + 1, r.nextInt(9) + 1, -a, a);
            case 2 -> new ProtectedSphereRegion(id, a, -a, a, r.nextInt(9) + 1, r.nextInt(9) + 1, r.nextInt(9) + 1);
            case 3 -> new ProtectedPolyhedronRegion(id, List.of(BlockVector3.at(a, a, a), BlockVector3.at(a + 9, a, a),
                BlockVector3.at(a, a + 9, a), BlockVector3.at(a, a, a + 9)));
            case 5 -> new ProtectedCompositeRegion(id, shapes(r, depth));
            case 6 -> new ProtectedCarvedRegion(id, cuboid("solid", a), shapes(r, depth));
            default -> cuboid(id, a);
        };
    }

    private static Map<String, ProtectedRegion> shapes(final Random r, final int depth) {
        final Map<String, ProtectedRegion> shapes = new LinkedHashMap<>();
        for (int i = r.nextInt(3); i >= 0; i--) {
            final String id = word(r) + i;
            shapes.put(id, shape(r, id, depth + 1));
        }
        return shapes;
    }

    private static String word(final Random r) {
        if (r.nextInt(4) != 0) {
            return WORDS[r.nextInt(WORDS.length)];
        }
        final StringBuilder b = new StringBuilder("w");
        for (int i = r.nextInt(12); i > 0; i--) {
            b.append(r.nextInt(3) == 0 ? (char) (1 + r.nextInt(0xFFFF)) : (char) (32 + r.nextInt(95)));
        }
        return b.toString();
    }

    private static Object raw(final Random r, final int depth) {
        return switch (r.nextInt(depth > 3 ? 7 : 9)) {
            case 0 -> r.nextInt();
            case 1 -> r.nextInt(100) - 50;
            case 2 -> (r.nextInt(1_000_000) - 500_000) / 1000.0;
            case 3 -> r.nextBoolean();
            case 4 -> r.nextLong();
            case 5, 6 -> r.nextInt(10) == 0 ? "" : word(r);
            case 7 -> {
                final List<Object> list = new ArrayList<>();
                for (int i = r.nextInt(4); i > 0; i--) {
                    list.add(r.nextBoolean() ? word(r) : (Object) r.nextInt(50));
                }
                yield list;
            }
            default -> {
                final Map<String, Object> map = new LinkedHashMap<>();
                for (int i = r.nextInt(4); i > 0; i--) {
                    map.put(word(r), raw(r, depth + 1));
                }
                yield map;
            }
        };
    }

    /**
     * One character removed, added or replaced, or the text cut off.
     */
    static String corrupt(final String text, final Random r) {
        final int at = r.nextInt(text.length());
        final char c = SOUP.charAt(r.nextInt(SOUP.length()));
        return switch (r.nextInt(4)) {
            case 0 -> text.substring(0, at) + text.substring(at + 1);
            case 1 -> text.substring(0, at) + c + text.substring(at);
            case 2 -> text.substring(0, at) + c + text.substring(at + 1);
            default -> text.substring(0, at);
        };
    }

    /**
     * A line dropped, repeated, swapped, moved in or out, or given another value.
     */
    static String rearrange(final String text, final Random r) {
        final String[] lines = text.split("(?<=\n)");
        final int i = r.nextInt(lines.length);
        final int j = r.nextInt(lines.length);
        switch (r.nextInt(6)) {
            case 0 -> lines[i] = "";
            case 1 -> lines[i] += lines[j];
            case 2 -> {
                final String line = lines[i];
                lines[i] = lines[j];
                lines[j] = line;
            }
            case 3 -> lines[i] = "  " + lines[i];
            case 4 -> lines[i] = lines[i].replaceFirst("^ {2}", "");
            default -> lines[i] = lines[i].replaceFirst("(?s)([:-]) .*", "$1 ") + WORDS[r.nextInt(WORDS.length)] + "\n";
        }
        return String.join("", lines);
    }
}
