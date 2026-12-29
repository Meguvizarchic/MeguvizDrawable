// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

import java.util.Arrays;

/** sRGB solid, ordered state color, or linear-gradient fill. */
public final class FillSpec {
    public enum Kind { SOLID, STATEFUL_SOLID, LINEAR_GRADIENT }
    private static final int MAX_STOPS = 64;
    private final Kind kind;
    private final int color;
    private final float startX, startY, endX, endY;
    private final int[] colors;
    private final float[] stops;
    private final StateColorList stateColors;
    private static final int[] NO_COLORS = new int[0];
    private static final float[] NO_STOPS = new float[0];
    /** Lazily cached {@link #hashCode()}; 0 means not computed yet (the String idiom, benign race). */
    private int hash;

    private FillSpec(Kind kind, int color, float startX, float startY, float endX,
            float endY, int[] ownedColors, float[] ownedStops, StateColorList stateColors) {
        this.kind = kind;
        this.color = color;
        this.startX = zero(startX);
        this.startY = zero(startY);
        this.endX = zero(endX);
        this.endY = zero(endY);
        // Empty arrays are immutable, so the solid and stateful kinds share one instance of each.
        this.colors = ownedColors;
        this.stops = ownedStops;
        this.stateColors = stateColors;
    }
    /** Creates a constant sRGB ARGB solid fill. */
    public static FillSpec solid(int color) {
        return new FillSpec(Kind.SOLID, color, 0, 0, 0, 0, NO_COLORS, NO_STOPS, null);
    }
    /**
     * Creates a stateful solid fill evaluated in declaration order (first match wins, no AOSP
     * second wildcard pass). Uses {@code fallbackColor} when no rule in {@code rules} matches.
     *
     * @throws NullPointerException if {@code rules} is null
     */
    public static FillSpec statefulSolid(StateColorList rules, int fallbackColor) {
        if (rules == null) throw new NullPointerException("rules");
        return new FillSpec(Kind.STATEFUL_SOLID, fallbackColor, 0, 0, 0, 0,
                NO_COLORS, NO_STOPS, rules);
    }
    /**
     * Creates a linear gradient fill. Endpoints and stops are bounds-relative coordinates in
     * {@code [0, 1]}; {@code start} and {@code end} must differ, and {@code colors}/{@code stops}
     * must have the same length in {@code [2, 64]} with non-decreasing finite stops. Input arrays
     * are defensively copied.
     *
     * @throws NullPointerException if {@code colors} or {@code stops} is null
     * @throws IllegalArgumentException if endpoints collapse or coordinates/stops are out of range
     */
    public static FillSpec linearGradient(float startX, float startY, float endX, float endY,
            int[] colors, float[] stops) {
        fraction(startX); fraction(startY); fraction(endX); fraction(endY);
        if (startX == endX && startY == endY) throw new IllegalArgumentException("gradient endpoints must differ");
        if (colors == null || stops == null) throw new NullPointerException("colors and stops");
        if (colors.length < 2 || colors.length > MAX_STOPS || colors.length != stops.length) {
            throw new IllegalArgumentException("gradient requires 2..64 color stops");
        }
        int[] colorCopy = colors.clone();
        float[] stopCopy = stops.clone();
        float previous = 0;
        for (int i = 0; i < stopCopy.length; i++) {
            float stop = stopCopy[i];
            finite(stop);
            if (stop < 0f || stop > 1f || (i > 0 && stop < previous)) {
                throw new IllegalArgumentException("stops must be ordered in [0,1]");
            }
            stop = zero(stop);
            stopCopy[i] = stop;
            previous = stop;
        }
        return new FillSpec(Kind.LINEAR_GRADIENT, 0, startX, startY, endX, endY, colorCopy, stopCopy, null);
    }
    public Kind kind() { return kind; }
    /**
     * Returns the ARGB color for {@link Kind#SOLID}.
     *
     * @throws IllegalStateException if {@link #kind()} is not {@link Kind#SOLID}
     */
    public int color() {
        if (kind != Kind.SOLID) throw new IllegalStateException("not a solid fill");
        return color;
    }
    /**
     * Returns the ordered state rules for {@link Kind#STATEFUL_SOLID}.
     *
     * @throws IllegalStateException if {@link #kind()} is not {@link Kind#STATEFUL_SOLID}
     */
    public StateColorList stateColors() {
        if (kind != Kind.STATEFUL_SOLID) throw new IllegalStateException("not a stateful fill");
        return stateColors;
    }
    /**
     * Returns the fallback ARGB color used when no rule in {@link #stateColors()} matches.
     *
     * @throws IllegalStateException if {@link #kind()} is not {@link Kind#STATEFUL_SOLID}
     */
    public int fallbackColor() {
        if (kind != Kind.STATEFUL_SOLID) throw new IllegalStateException("not a stateful fill");
        return color;
    }
    public float startX() { return startX; }
    public float startY() { return startY; }
    public float endX() { return endX; }
    public float endY() { return endY; }
    /** Returns a defensive copy of gradient stop colors (empty for non-gradient fills). */
    public int[] colors() { return colors.clone(); }
    /** Returns a defensive copy of gradient stop positions in {@code [0, 1]} (empty for non-gradient fills). */
    public float[] stops() { return stops.clone(); }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof FillSpec)) return false;
        FillSpec that = (FillSpec) other;
        if (kind != that.kind) return false;
        if (hash != 0 && that.hash != 0 && hash != that.hash) return false;
        if (kind == Kind.SOLID) {
            return color == that.color;
        }
        if (kind == Kind.STATEFUL_SOLID) {
            return color == that.color && stateColors.equals(that.stateColors);
        }
        return Float.floatToIntBits(startX) == Float.floatToIntBits(that.startX)
                && Float.floatToIntBits(startY) == Float.floatToIntBits(that.startY)
                && Float.floatToIntBits(endX) == Float.floatToIntBits(that.endX)
                && Float.floatToIntBits(endY) == Float.floatToIntBits(that.endY)
                && Arrays.equals(colors, that.colors) && Arrays.equals(stops, that.stops);
    }
    @Override public int hashCode() {
        int cached = this.hash;
        if (cached != 0) return cached;
        // Enum ordinal, not Enum.hashCode(): identity hashes differ between runs, and a cached
        // value should be reproducible. Equality is unchanged.
        int hash = 31 * kind.ordinal() + color;
        hash = 31 * hash + Float.floatToIntBits(startX);
        hash = 31 * hash + Float.floatToIntBits(startY);
        hash = 31 * hash + Float.floatToIntBits(endX);
        hash = 31 * hash + Float.floatToIntBits(endY);
        hash = 31 * hash + Arrays.hashCode(colors);
        hash = 31 * hash + Arrays.hashCode(stops);
        hash = 31 * hash + (stateColors == null ? 0 : stateColors.hashCode());
        this.hash = hash;
        return hash;
    }
    private static float zero(float value) { return value == 0f ? 0f : value; }
    private static void finite(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) throw new IllegalArgumentException("value must be finite");
    }
    private static void fraction(float value) {
        finite(value);
        if (value < 0f || value > 1f) throw new IllegalArgumentException("coordinate must be in [0,1]");
    }
}
