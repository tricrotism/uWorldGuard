package com.tricrotism.uworldguard.flags;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class IntegerFlag extends Flag<Integer> {

    public IntegerFlag(final String name) {
        super(name);
    }

    @Override
    public @Nullable Integer parse(final String input) {
        try {
            return Integer.parseInt(input.trim());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /**
     * A stored number outside the {@code int} range is refused rather than wrapped into a different value.
     */
    @Override
    public @Nullable Integer unmarshal(final Object stored) {
        if (stored instanceof Number n) {
            final double value = n.doubleValue();
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? n.intValue() : null;
        }
        return parse(String.valueOf(stored));
    }

    @Override
    public Object marshal(final Integer value) {
        return value;
    }
}
