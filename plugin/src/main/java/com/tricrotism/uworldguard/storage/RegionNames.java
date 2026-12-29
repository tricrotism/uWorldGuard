package com.tricrotism.uworldguard.storage;

import org.bukkit.configuration.InvalidConfigurationException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.CollectionEndEvent;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.nodes.NodeId;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.resolver.Resolver;

import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses a hand-written document in which Bukkit would leave something out without a word, so that the
 * next save would drop it: a name that is there twice in one place, of which only the last is loaded, and
 * a region's name with nothing under it. An explicit {@code null} is taken as meant.
 *
 * <p>SnakeYAML can refuse repeated keys itself, but it takes {@code 7} and {@code "7"} for two names while
 * Bukkit makes one of them, and it does not say in which region. So the parser's events are read here,
 * without building the document a second time, and names are compared as Bukkit writes them.
 */
@NullMarked
final class RegionNames {

    private static final String SECTION = "regions";

    /**
     * Turns a plain scalar into the value Bukkit's own loader gets from it.
     */
    private static final class Values extends SafeConstructor {
        Values() {
            super(new LoaderOptions());
        }

        String of(final Tag tag, final ScalarEvent scalar) {
            return String.valueOf(constructObject(
                new ScalarNode(tag, scalar.getValue(), scalar.getStartMark(), scalar.getEndMark(), scalar.getScalarStyle())));
        }
    }

    /**
     * A mapping or list that is being read. In a mapping, nodes are a key and its value in turn.
     */
    private static final class Level {
        final boolean mapping;
        final boolean ignoresCase;
        final Set<String> names = new HashSet<>();
        @Nullable String key;

        Level(final boolean mapping, final boolean ignoresCase) {
            this.mapping = mapping;
            this.ignoresCase = ignoresCase;
        }
    }

    private final Deque<Level> levels = new ArrayDeque<>();
    private final Resolver resolver = new Resolver();
    private final Values values = new Values();
    private @Nullable String region;
    private boolean inRegions;

    private RegionNames() {}

    static void check(final String text) throws InvalidConfigurationException {
        if (!DistinctNames.proven(text)) {
            checkFully(text);
        }
    }

    /**
     * Parses the whole document again, which costs about as much as loading it.
     */
    static void checkFully(final String text) throws InvalidConfigurationException {
        final LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(Integer.MAX_VALUE);
        final RegionNames names = new RegionNames();
        for (final Event event : new Yaml(options).parse(new StringReader(text))) {
            names.read(event);
        }
    }

    private void read(final Event event) throws InvalidConfigurationException {
        if (event instanceof CollectionStartEvent) {
            final Level parent = levels.peek();
            final boolean flags = parent != null && "flags".equals(parent.key);
            levels.push(new Level(event instanceof MappingStartEvent, levels.size() == 1 || flags));
        } else if (event instanceof CollectionEndEvent) {
            levels.pop();
            completed(null);
        } else if (event instanceof final ScalarEvent scalar) {
            completed(scalar);
        } else if (event instanceof AliasEvent) {
            completed(null);
        }
    }

    /**
     * A node has ended. One that is not a scalar has no name to compare.
     */
    private void completed(final @Nullable ScalarEvent scalar) throws InvalidConfigurationException {
        final Level level = levels.peek();
        if (level == null || !level.mapping) {
            return;
        }
        if (level.key != null) {
            if (inRegions && levels.size() == 2 && scalar != null && scalar.isPlain() && scalar.getValue().isEmpty()) {
                throw new InvalidConfigurationException("region '" + level.key
                    + "' has nothing under its name. Restore it, or delete that line if the region is not wanted");
            }
            level.key = null;
            return;
        }
        final String name = scalar == null ? "" : nameOf(scalar);
        level.key = name;
        if (levels.size() == 1) {
            inRegions = name.equals(SECTION);
        } else if (levels.size() == 2) {
            region = name;
        }
        if (scalar != null && inRegions && !(scalar.isPlain() && name.equals("<<"))
            && !level.names.add(level.ignoresCase ? name.toLowerCase(Locale.ROOT) : name)) {
            throw twice(name);
        }
    }

    private String nameOf(final ScalarEvent scalar) {
        final Tag tag = scalar.getTag() == null || scalar.getTag().equals("!")
            ? resolver.resolve(NodeId.scalar, scalar.getValue(), scalar.getImplicit().canOmitTagInPlainScalar())
            : new Tag(scalar.getTag());
        return tag.equals(Tag.STR) || tag.equals(Tag.MERGE) ? scalar.getValue() : values.of(tag, scalar);
    }

    private InvalidConfigurationException twice(final String name) {
        return switch (levels.size()) {
            case 1 -> new InvalidConfigurationException("it has more than one 'regions:' section, and only the last one"
                + " could be loaded. Put all regions under one 'regions:' line");
            case 2 -> regionTwice(name);
            default -> new InvalidConfigurationException("'" + name + "' is there twice in region '" + region
                + "', and only one of the two could be loaded. Put everything under one of them, or delete the other");
        };
    }

    static InvalidConfigurationException regionTwice(final String id) {
        return new InvalidConfigurationException("region '" + id
            + "' is there twice, and only one of the two could be loaded. Rename or delete one of them");
    }
}
