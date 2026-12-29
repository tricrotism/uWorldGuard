package com.tricrotism.uworldguard.storage;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Proves for most documents, at a fraction of the cost, that {@link RegionNames} has nothing against them.
 *
 * <p>Reads line by line and only knows what a region file usually consists of: a name and a value on one
 * line, a name with more below it, and lists of single values. At anything else, a value over several
 * lines, an anchor, a name YAML could read as a number, it gives up, and the full check decides. The same
 * goes for a name that is there twice, so this never refuses a document itself.
 *
 * <p>Only for a document SnakeYAML has already read without an error.
 */
@NullMarked
final class DistinctNames {

    /**
     * A mapping whose names start in the same column.
     */
    private static final class Level {
        final int column;
        final boolean ignoresCase;
        final Set<String> names = new HashSet<>();
        String last = "";

        Level(final int column, final boolean ignoresCase) {
            this.column = column;
            this.ignoresCase = ignoresCase;
        }

        boolean add(final String name) {
            last = name;
            return names.add(ignoresCase ? name.toLowerCase(Locale.ROOT) : name);
        }
    }

    private static final int REGIONS_DEPTH = 2;
    private static final int NO_LIST = -1;

    private final String text;
    private final Deque<Level> levels = new ArrayDeque<>();
    /**
     * Whether the last line was a name without a value, so what it holds is still to come.
     */
    private boolean open;
    private int list = NO_LIST;

    private DistinctNames(final String text) {
        this.text = text;
    }

    /**
     * @return {@code false} when this cannot tell
     */
    static boolean proven(final String text) {
        return new DistinctNames(text).read();
    }

    private boolean read() {
        for (int from = 0; from < text.length(); ) {
            final int lineBreak = text.indexOf('\n', from);
            final int next = lineBreak < 0 ? text.length() : lineBreak + 1;
            int end = lineBreak < 0 ? text.length() : lineBreak;
            if (end > from && lineBreak >= 0 && text.charAt(end - 1) == '\r') {
                end--;
            }
            for (int i = from; i < end; i++) {
                if (RegionSerializer.unprintable(text.charAt(i))) {
                    if (i + 1 >= end || !Character.isSurrogatePair(text.charAt(i), text.charAt(i + 1))) {
                        return false;
                    }
                    i++;
                }
            }
            while (end > from && text.charAt(end - 1) == ' ') {
                end--;
            }
            int start = from;
            while (start < end && text.charAt(start) == ' ') {
                start++;
            }
            if (start < end && text.charAt(start) != '#' && !readLine(start - from, start, end)) {
                return false;
            }
            from = next;
        }
        return !(open && levels.size() == REGIONS_DEPTH);
    }

    private boolean readLine(final int column, final int start, final int end) {
        return text.charAt(start) == '-' ? readItem(column, start, end) : readName(column, start, end);
    }

    private boolean readItem(final int column, final int start, final int end) {
        if (start + 2 >= end || text.charAt(start + 1) != ' ' || levels.isEmpty() || column < levels.getFirst().column) {
            return false;
        }
        if (open) {
            open = false;
            list = column;
        } else if (list != column) {
            return false;
        }
        int value = start + 2;
        while (text.charAt(value) == ' ') {
            value++;
        }
        return isOneValue(value, end);
    }

    private boolean readName(final int column, final int start, final int end) {
        final int colon;
        final String name;
        final char first = text.charAt(start);
        if (first == '"' || first == '\'') {
            colon = text.indexOf(first, start + 1) + 1;
            if (colon == 0 || colon >= end || text.charAt(colon) != ':') {
                return false;
            }
            name = text.substring(start + 1, colon - 1);
            if (!isPlainInQuotes(name)) {
                return false;
            }
        } else {
            colon = text.indexOf(':', start);
            if (colon < 0 || colon >= end) {
                return false;
            }
            name = text.substring(start, colon);
            if (!RegionSerializer.plainSafe(name)) {
                return false;
            }
        }
        if (colon + 1 < end && text.charAt(colon + 1) != ' ' || !enter(column) || !levels.getFirst().add(name)) {
            return false;
        }
        int value = colon + 1;
        while (value < end && text.charAt(value) == ' ') {
            value++;
        }
        open = value == end;
        list = NO_LIST;
        return open || isOneValue(value, end);
    }

    /**
     * Goes to the mapping a name in {@code column} belongs to, which is a new one below an open name.
     */
    private boolean enter(final int column) {
        final @Nullable Level current = levels.peek();
        if (current == null || column > current.column) {
            if (current != null && !open) {
                return false;
            }
            levels.push(new Level(column, levels.size() == 1 || current != null && current.last.equals("flags")));
            return true;
        }
        if (open && levels.size() == REGIONS_DEPTH) {
            return false;
        }
        while (levels.size() > 1 && levels.getFirst().column > column) {
            levels.pop();
        }
        return levels.getFirst().column == column;
    }

    private static boolean isPlainInQuotes(final String name) {
        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.')) {
                return false;
            }
        }
        return !name.isEmpty();
    }

    /**
     * Whether a value starts at {@code start} and ends in this line, as far as this line shows. One that
     * goes on in the next line is noticed there, as that line stands deeper than any name may.
     */
    private boolean isOneValue(final int start, final int end) {
        final char first = text.charAt(start);
        return switch (first) {
            case '"', '\'' -> closing(first, start, end) == end - 1;
            case '[' -> isFlatList(start, end);
            case '{' -> end == start + 2 && text.charAt(start + 1) == '}';
            default -> isPlain(first, start, end);
        };
    }

    private int closing(final char quote, final int start, final int end) {
        for (int i = start + 1; i < end; i++) {
            final char c = text.charAt(i);
            if (c == '\\' && quote == '"') {
                i++;
            } else if (c == quote) {
                if (quote == '"' || i + 1 >= end || text.charAt(i + 1) != quote) {
                    return i;
                }
                i++;
            }
        }
        return -1;
    }

    private boolean isFlatList(final int start, final int end) {
        for (int i = start + 1; i < end - 1; i++) {
            final char c = text.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == ' ' || c == ',' || c == '-'
                || c == '.' || c == '_')) {
                return false;
            }
        }
        return end - 1 > start && text.charAt(end - 1) == ']';
    }

    private boolean isPlain(final char first, final int start, final int end) {
        if (!Character.isLetterOrDigit(first) && first != '_' && first != '<' && first != '/' && first != '.'
            && !(first == '-' && start + 1 < end && text.charAt(start + 1) != ' ')) {
            return false;
        }
        for (int i = text.indexOf(':', start); i >= 0 && i < end; i = text.indexOf(':', i + 1)) {
            if (i + 1 == end || text.charAt(i + 1) == ' ') {
                return false;
            }
        }
        return true;
    }
}
