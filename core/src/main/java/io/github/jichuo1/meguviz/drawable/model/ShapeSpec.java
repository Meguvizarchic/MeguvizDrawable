// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

import java.util.Arrays;

/**
 * Immutable, value-comparable built-in shapes ({@link Kind#RECTANGLE}, {@link Kind#ELLIPSE},
 * {@link Kind#ROUND_RECT}).
 *
 * <p>Rounded corners use eight components in {@code (TLx, TLy, TRx, TRy, BRx, BRy, BLx, BLy)}
 * order. Uniform rounded rectangles created via {@link #roundRect(Length)} (or eight equal
 * components) take a zero-array, zero-{@code Path} rendering fast path in {@code RecipeDrawable}
 * and produce convex {@code Outline} geometry in {@code RecipeRipples}.</p>
 */
public final class ShapeSpec {
    public enum Kind { RECTANGLE, ELLIPSE, ROUND_RECT }
    private static final Length[] NO_RADII = new Length[0];
    private static final int UNIFORM_ARRAY_BASE;
    private static final int UNIFORM_ARRAY_MULT;
    static {
        // Closed-form coefficients for Arrays.hashCode(new Length[8]) with 8 equal elements:
        // h = 31^8 * 1 + (31^7 + ... + 31 + 1) * elementHash (exact in 32-bit modular arithmetic).
        int base = 1;
        int mult = 0;
        for (int i = 0; i < 8; i++) {
            base = 31 * base;
            mult = 31 * mult + 1;
        }
        UNIFORM_ARRAY_BASE = base;
        UNIFORM_ARRAY_MULT = mult;
    }

    private final Kind kind;
    private final Length uniformRadius;
    private final Length[] radii;
    /** Lazily cached {@link #hashCode()}; 0 means not computed yet (the String idiom, benign race). */
    private int hash;

    private ShapeSpec(Kind kind, Length uniformRadius, Length[] ownedRadii) {
        this.kind = kind;
        this.uniformRadius = uniformRadius;
        this.radii = ownedRadii;
    }
    public static ShapeSpec rectangle() { return new ShapeSpec(Kind.RECTANGLE, null, NO_RADII); }
    public static ShapeSpec ellipse() { return new ShapeSpec(Kind.ELLIPSE, null, NO_RADII); }
    /**
     * Creates a uniform rounded rectangle where all eight corner components equal {@code radius}.
     * Enables the zero-array, zero-{@code Path} fast path on Android Canvas.
     *
     * @throws NullPointerException if {@code radius} is null
     * @throws IllegalArgumentException if {@code radius.value() < 0}
     */
    public static ShapeSpec roundRect(Length radius) {
        if (radius == null) throw new NullPointerException("radius");
        if (radius.value() < 0) throw new IllegalArgumentException("negative radius");
        return new ShapeSpec(Kind.ROUND_RECT, radius, null);
    }
    /**
     * Creates a rounded rectangle with circular corners {@code (topLeft, topRight, bottomRight,
     * bottomLeft)}. Automatically collapses to the uniform fast path when all four corners match.
     *
     * @throws NullPointerException if any corner radius is null
     * @throws IllegalArgumentException if any corner radius is negative
     */
    public static ShapeSpec roundRect(Length topLeft, Length topRight, Length bottomRight, Length bottomLeft) {
        if (topLeft == null) throw new NullPointerException("topLeft");
        if (topRight == null) throw new NullPointerException("topRight");
        if (bottomRight == null) throw new NullPointerException("bottomRight");
        if (bottomLeft == null) throw new NullPointerException("bottomLeft");
        if (topLeft.value() < 0 || topRight.value() < 0
                || bottomRight.value() < 0 || bottomLeft.value() < 0) {
            throw new IllegalArgumentException("negative radius");
        }
        if (topLeft.equals(topRight) && topLeft.equals(bottomRight) && topLeft.equals(bottomLeft)) {
            return new ShapeSpec(Kind.ROUND_RECT, topLeft, null);
        }
        return new ShapeSpec(Kind.ROUND_RECT, null, new Length[] {
                topLeft, topLeft, topRight, topRight, bottomRight, bottomRight, bottomLeft, bottomLeft
        });
    }
    /**
     * Creates a rounded rectangle from eight non-negative corner components in
     * {@code (TLx, TLy, TRx, TRy, BRx, BRy, BLx, BLy)} order. Automatically collapses to the
     * uniform fast path if all eight components are equal.
     *
     * @throws NullPointerException if any component is null
     * @throws IllegalArgumentException if {@code radii} is null, length != 8, or any component is negative
     */
    public static ShapeSpec roundRect(Length... radii) {
        if (radii == null || radii.length != 8) {
            throw new IllegalArgumentException("eight corner components required");
        }
        Length[] copy = radii.clone();
        Length first = copy[0];
        boolean uniform = true;
        for (int i = 0; i < 8; i++) {
            Length radius = copy[i];
            if (radius == null) throw new NullPointerException("radius");
            if (radius.value() < 0) throw new IllegalArgumentException("negative radius");
            if (uniform && i > 0 && !first.equals(radius)) {
                uniform = false;
            }
        }
        if (uniform) {
            return new ShapeSpec(Kind.ROUND_RECT, first, null);
        }
        return new ShapeSpec(Kind.ROUND_RECT, null, copy);
    }
    public Kind kind() { return kind; }
    /** Returns the uniform corner radius when this is a uniform rounded rectangle (zero-copy), otherwise null. */
    public Length uniformRadius() { return uniformRadius; }
    /**
     * Returns the corner radius component at {@code index} in {@code [0, 7]} without allocating an
     * array copy. Prefer this or {@link #uniformRadius()} over {@link #radii()} in hot paths.
     *
     * @throws IndexOutOfBoundsException if not {@link Kind#ROUND_RECT} or {@code index} is out of {@code [0, 7]}
     */
    public Length radiusAt(int index) {
        if (kind != Kind.ROUND_RECT || index < 0 || index >= 8) {
            throw new IndexOutOfBoundsException("index: " + index);
        }
        return uniformRadius != null ? uniformRadius : radii[index];
    }
    /** Returns a defensive copy of the eight corner components (or an empty array for non-rounded shapes). */
    public Length[] radii() {
        if (uniformRadius != null) {
            Length r = uniformRadius;
            return new Length[] { r, r, r, r, r, r, r, r };
        }
        return radii.clone();
    }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ShapeSpec)) return false;
        ShapeSpec that = (ShapeSpec) other;
        if (kind != that.kind) return false;
        if (hash != 0 && that.hash != 0 && hash != that.hash) return false;
        if (kind != Kind.ROUND_RECT) return true;
        if (uniformRadius != null) {
            return that.uniformRadius != null && uniformRadius.equals(that.uniformRadius);
        }
        return that.uniformRadius == null && Arrays.equals(radii, that.radii);
    }
    @Override public int hashCode() {
        int cached = this.hash;
        if (cached != 0) return cached;
        int radiiHash;
        if (uniformRadius != null) {
            radiiHash = UNIFORM_ARRAY_BASE + UNIFORM_ARRAY_MULT * uniformRadius.hashCode();
        } else {
            radiiHash = Arrays.hashCode(radii);
        }
        int hash = 31 * kind.ordinal() + radiiHash;
        this.hash = hash;
        return hash;
    }
}
