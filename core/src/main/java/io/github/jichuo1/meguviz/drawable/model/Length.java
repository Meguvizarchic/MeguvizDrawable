// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

/**
 * An immutable, unresolved length in {@link Unit#PX}, {@link Unit#DP}, or
 * {@link Unit#BOUNDS_FRACTION}.
 *
 * <p>Rejects {@code NaN} and infinities, canonicalizes {@code -0.0f} to {@code +0.0f}, and produces
 * deterministic cross-process {@link #hashCode()} values. {@link Unit#DP} is resolved against the
 * drawable's fixed density; {@link Unit#BOUNDS_FRACTION} resolves against its explicit
 * {@link Axis}.</p>
 */
public final class Length {
    public enum Unit { PX, DP, BOUNDS_FRACTION }
    public enum Axis { WIDTH, HEIGHT }

    private final Unit unit;
    private final float value;
    private final Axis axis;

    private Length(Unit unit, float value, Axis axis) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw new IllegalArgumentException("length must be finite");
        }
        this.unit = unit;
        this.value = value == 0f ? 0f : value;
        this.axis = axis;
    }

    /** Finite pixel length. @throws IllegalArgumentException if {@code value} is NaN or infinite */
    public static Length px(float value) { return new Length(Unit.PX, value, null); }
    /** Finite density-independent pixel length. @throws IllegalArgumentException if {@code value} is NaN or infinite */
    public static Length dp(float value) { return new Length(Unit.DP, value, null); }
    /**
     * A bounds-relative ratio in the inclusive interval {@code [0, 1]} along {@code axis}.
     *
     * @throws NullPointerException if {@code axis} is null
     * @throws IllegalArgumentException if {@code value} is non-finite or outside {@code [0, 1]}
     */
    public static Length boundsFraction(float value, Axis axis) {
        if (axis == null) throw new NullPointerException("axis");
        if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f || value > 1f) {
            throw new IllegalArgumentException("bounds fraction must be in [0,1]");
        }
        return new Length(Unit.BOUNDS_FRACTION, value, axis);
    }
    public Unit unit() { return unit; }
    public float value() { return value; }
    /** Returns null for PX and DP. */
    public Axis axis() { return axis; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof Length)) return false;
        Length that = (Length) other;
        return unit == that.unit && axis == that.axis
                && Float.floatToIntBits(value) == Float.floatToIntBits(that.value);
    }
    @Override public int hashCode() {
        // Enum.hashCode() is an identity hash: it differs between JVM processes, so any recipe
        // containing a Length used to hash differently in each process. Ordinals are part of the
        // compiled enum contract and make the hash of an immutable value reproducible everywhere.
        int result = 31 * unit.ordinal() + Float.floatToIntBits(value);
        return 31 * result + (axis == null ? 0 : axis.ordinal());
    }
}
