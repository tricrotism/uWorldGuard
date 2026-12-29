package com.tricrotism.uworldguard.storage;

import com.tricrotism.uworldguard.domain.DefaultDomain;
import com.tricrotism.uworldguard.flags.Flags;
import com.tricrotism.uworldguard.region.*;
import com.tricrotism.uworldguard.util.BlockVector3;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * Reads the exact text {@link RegionSerializer#streamed} writes, without building a YAML tree. It
 * reads the whole document or refuses it, and never guesses: anything the writer would not have put
 * there, a hand edit included, is refused and left to SnakeYAML.
 *
 * <p>The server's SnakeYAML differs between versions, so a value is only accepted when every version
 * reads it the same way. That leaves out numbers with an exponent, infinities and NaN, which the
 * writer can produce.
 */
@NullMarked
final class RegionReader {

    /**
     * One region with what can only be applied once the whole document has been read.
     */
    record Stored(ProtectedRegion region, @Nullable String parent, Map<String, Object> flags) {}

    /**
     * The deepest indent read. SnakeYAML refuses 50 nested levels, and a level is two spaces.
     */
    private static final String SPACES = " ".repeat(64);
    /**
     * SnakeYAML refuses a key longer than 1024 characters as written.
     */
    private static final int MAX_KEY = 1000;

    private static final class Refused extends RuntimeException {
        Refused() {
            super(null, null, false, false);
        }
    }

    private final String text;
    private int at;

    private RegionReader(final String text) {
        this.text = text;
    }

    /**
     * Running off the end of the text, a number that does not parse and a shape its class rejects are
     * refusals too, so every runtime exception is one.
     *
     * @return the regions by lower case id in document order, or {@code null} when the document is
     *     refused, also for two ids that differ only in case
     */
    static @Nullable Map<String, Stored> read(final String text) {
        try {
            return new RegionReader(text).document();
        } catch (final RuntimeException _) {
            return null;
        }
    }

    private Map<String, Stored> document() {
        final Map<String, Stored> regions = new LinkedHashMap<>();
        expect("regions:");
        if (!accept(" {}\n")) {
            expect("\n");
            do {
                final String id = key(2);
                expect("\n");
                putNew(regions, id.toLowerCase(Locale.ROOT), region(id));
            } while (at < text.length());
        }
        if (at != text.length()) {
            throw new Refused();
        }
        return regions;
    }

    private Stored region(final String id) {
        final ProtectedRegion region = shape(id, 4);
        region.setPriority(number(4, "priority"));
        String parent = null;
        if (accept("    parent: ")) {
            parent = string();
            expect("\n");
        }
        expect("    owners:\n");
        domain(region.getOwners());
        expect("    members:\n");
        domain(region.getMembers());
        expect("    flags:");
        if (accept(" {}\n")) {
            return new Stored(region, parent, Map.of());
        }
        expect("\n");
        final Map<String, Object> flags = mapping(6);
        final Set<String> names = new HashSet<>();
        for (final Map.Entry<String, Object> flag : flags.entrySet()) {
            if (!names.add(flag.getKey().toLowerCase(Locale.ROOT))) {
                throw new Refused();
            }
            // a flag is handed Bukkit's section for a map, and may read it differently from a Map
            if (flag.getValue() instanceof Map && Flags.get(flag.getKey().replaceFirst("-group$", "")) != null) {
                throw new Refused();
            }
        }
        return new Stored(region, parent, flags);
    }

    private ProtectedRegion shape(final String id, final int indent) {
        field(indent, "type");
        expect(" ");
        return switch (line()) {
            case "cuboid" -> new ProtectedCuboidRegion(id, vec(indent, "min"), vec(indent, "max"));
            case "polygon" -> new ProtectedPolygonRegion(id, points(indent, 2),
                number(indent, "min-y"), number(indent, "max-y"));
            case "cylinder" -> new ProtectedCylinderRegion(id,
                number(indent, "center-x"), number(indent, "center-z"),
                number(indent, "radius-x"), number(indent, "radius-z"),
                number(indent, "min-y"), number(indent, "max-y"));
            case "sphere" -> new ProtectedSphereRegion(id,
                number(indent, "center-x"), number(indent, "center-y"), number(indent, "center-z"),
                number(indent, "radius-x"), number(indent, "radius-y"), number(indent, "radius-z"));
            case "global" -> new GlobalProtectedRegion();
            case "polyhedron" -> new ProtectedPolyhedronRegion(id, points(indent, 3));
            case "composite" -> new ProtectedCompositeRegion(id, shapes(indent, "parts"));
            case "carved" -> {
                field(indent, "solid");
                expect("\n");
                yield new ProtectedCarvedRegion(id, shape("solid", indent + 2), shapes(indent, "holes"));
            }
            default -> throw new Refused();
        };
    }

    private Map<String, ProtectedRegion> shapes(final int indent, final String name) {
        field(indent, name);
        expect("\n");
        final Map<String, ProtectedRegion> shapes = new LinkedHashMap<>();
        do {
            final String id = key(indent + 2);
            expect("\n");
            putNew(shapes, id, shape(id, indent + 4));
        } while (indented(indent + 2));
        return shapes;
    }

    private BlockVector3 vec(final int indent, final String name) {
        field(indent, name);
        expect("\n");
        return BlockVector3.at(coordinate(indent), coordinate(indent), coordinate(indent));
    }

    private int coordinate(final int indent) {
        if (!item(indent)) {
            throw new Refused();
        }
        return integer(line());
    }

    private List<BlockVector3> points(final int indent, final int axes) {
        field(indent, "points");
        expect("\n");
        final List<BlockVector3> points = new ArrayList<>();
        while (item(indent)) {
            final String[] parts = line().split(",", -1);
            if (parts.length != axes) {
                throw new Refused();
            }
            points.add(BlockVector3.at(integer(parts[0]), axes == 3 ? integer(parts[1]) : 0, integer(parts[axes - 1])));
        }
        return points;
    }

    private void domain(final DefaultDomain domain) {
        expect("      players:");
        if (!accept(" []\n")) {
            expect("\n      - ");
            do {
                final String raw = line();
                final UUID uuid = UUID.fromString(raw);
                if (!uuid.toString().equals(raw)) {
                    throw new Refused();
                }
                domain.addPlayer(uuid);
            } while (accept("      - "));
        }
        expect("      groups:");
        if (!accept(" []\n")) {
            expect("\n      - ");
            do {
                domain.addGroup(string());
                expect("\n");
            } while (accept("      - "));
        }
    }

    private Map<String, Object> mapping(final int indent) {
        final Map<String, Object> values = new LinkedHashMap<>();
        do {
            putNew(values, key(indent), value(indent));
        } while (indented(indent));
        return values;
    }

    /**
     * What follows a key at {@code indent}: a scalar on its line, a list at the same indent, or a
     * mapping one level deeper.
     */
    private Object value(final int indent) {
        if (accept(" {}\n")) {
            return new LinkedHashMap<>();
        }
        if (accept(" []\n")) {
            return new ArrayList<>();
        }
        if (!accept("\n")) {
            expect(" ");
            return scalar();
        }
        if (indented(indent + 2)) {
            return mapping(indent + 2);
        }
        final List<Object> list = new ArrayList<>();
        while (item(indent)) {
            list.add(scalar());
        }
        if (list.isEmpty()) {
            throw new Refused();
        }
        return list;
    }

    private Object scalar() {
        if (accept("true\n")) {
            return Boolean.TRUE;
        }
        if (accept("false\n")) {
            return Boolean.FALSE;
        }
        final char first = text.charAt(at);
        if (first == '-' || first >= '0' && first <= '9') {
            return number(line());
        }
        final String string = string();
        expect("\n");
        return string;
    }

    /**
     * Only the spelling Java itself prints is accepted, which leaves no room for octal, underscores,
     * a plus sign or a leading zero.
     */
    private static Number number(final String raw) {
        if (raw.indexOf('.') < 0) {
            final long value = Long.parseLong(raw);
            if (!Long.toString(value).equals(raw)) {
                throw new Refused();
            }
            if (value == (int) value) {
                return (int) value;
            }
            return value;
        }
        final double value = Double.parseDouble(raw);
        if (raw.indexOf('E') >= 0 || !Double.toString(value).equals(raw)) {
            throw new Refused();
        }
        return value;
    }

    private static int integer(final String raw) {
        if (number(raw) instanceof Integer value) {
            return value;
        }
        throw new Refused();
    }

    private int number(final int indent, final String name) {
        field(indent, name);
        expect(" ");
        return integer(line());
    }

    private void field(final int indent, final String name) {
        if (!indented(indent)) {
            throw new Refused();
        }
        at += indent;
        expect(name);
        expect(":");
    }

    /**
     * Bukkit reads {@code ==} as a serialized object, and an empty key or its own path separator as
     * a path.
     */
    private String key(final int indent) {
        if (!indented(indent)) {
            throw new Refused();
        }
        at += indent;
        final int start = at;
        final String key = string();
        if (at - start > MAX_KEY || key.isEmpty() || key.equals("==") || key.indexOf(RegionSerializer.SEPARATOR) >= 0) {
            throw new Refused();
        }
        expect(":");
        return key;
    }

    /**
     * A string as {@link RegionSerializer} writes one, plain or double quoted.
     */
    private String string() {
        if (text.charAt(at) == '"') {
            return quoted();
        }
        int end = at;
        while (text.charAt(end) != '\n' && text.charAt(end) != ':') {
            end++;
        }
        final String plain = text.substring(at, end);
        if (!RegionSerializer.plainSafe(plain)) {
            throw new Refused();
        }
        at = end;
        return plain;
    }

    private String quoted() {
        final StringBuilder out = new StringBuilder();
        for (int i = at + 1; ; i++) {
            char c = text.charAt(i);
            if (c == '"') {
                at = i + 1;
                return out.toString();
            }
            if (c == '\\') {
                c = switch (text.charAt(++i)) {
                    case '"' -> '"';
                    case '\\' -> '\\';
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    case 'u' -> {
                        i += 4;
                        yield (char) HexFormat.fromHexDigits(text, i - 3, i + 1);
                    }
                    default -> throw new Refused();
                };
            } else if (Character.isHighSurrogate(c) && Character.isLowSurrogate(text.charAt(i + 1))) {
                out.append(c);
                c = text.charAt(++i);
            } else if (RegionSerializer.unprintable(c)) {
                throw new Refused();
            }
            out.append(c);
        }
    }

    private boolean item(final int indent) {
        if (!text.regionMatches(at, SPACES, 0, indent) || !text.startsWith("- ", at + indent)) {
            return false;
        }
        at += indent + 2;
        return true;
    }

    private boolean indented(final int indent) {
        return text.regionMatches(at, SPACES, 0, indent) && text.charAt(at + indent) != ' ';
    }

    private String line() {
        final int end = text.indexOf('\n', at);
        final String line = text.substring(at, end);
        at = end + 1;
        return line;
    }

    private void expect(final String literal) {
        if (!accept(literal)) {
            throw new Refused();
        }
    }

    private boolean accept(final String literal) {
        if (!text.startsWith(literal, at)) {
            return false;
        }
        at += literal.length();
        return true;
    }

    private static <T> void putNew(final Map<String, T> into, final String key, final T value) {
        if (into.putIfAbsent(key, value) != null) {
            throw new Refused();
        }
    }
}
