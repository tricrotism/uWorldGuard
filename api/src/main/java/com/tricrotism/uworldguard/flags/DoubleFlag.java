package com.tricrotism.uworldguard.flags;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

@NullMarked
public final class DoubleFlag extends Flag<Double> {

    public DoubleFlag(final String name) {
        super(name);
    }

    /**
     * {@code NaN} and the infinities are refused: a consumer such as {@code setWalkSpeed} throws on them.
     */
    @Override
    public @Nullable Double parse(final String input) {
        try {
            final double value = Double.parseDouble(input.trim());
            return Double.isFinite(value) ? value : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    @Override
    public @Nullable Double unmarshal(final Object stored) {
        if (stored instanceof Number n) {
            final double value = n.doubleValue();
            return Double.isFinite(value) ? value : null;
        }
        return parse(String.valueOf(stored));
    }

    @Override
    public Object marshal(final Double value) {
        return value;
    }
}
