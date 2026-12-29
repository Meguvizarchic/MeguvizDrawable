// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

/**
 * Immutable centered stroke specification.
 *
 * <p>The stroke is centered along the shape perimeter (insetting the shape bounds by half the
 * stroke width). Transparent colors still retain their stroke width and inset; in
 * {@code RecipeDrawable}, a resolved stroke width greater than or equal to the bounds width or
 * height is rejected in {@code onBoundsChange}.</p>
 */
public final class StrokeSpec {
    private final Length width;
    private final int color;

    /**
     * @param width non-negative stroke width
     * @param color ARGB stroke color
     * @throws NullPointerException if {@code width} is null
     * @throws IllegalArgumentException if {@code width.value() < 0}
     */
    public StrokeSpec(Length width, int color) {
        if (width == null) throw new NullPointerException("width");
        if (width.value() < 0) throw new IllegalArgumentException("negative stroke width");
        this.width = width;
        this.color = color;
    }
    public Length width() { return width; }
    public int color() { return color; }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof StrokeSpec)) return false;
        StrokeSpec that = (StrokeSpec) other;
        return width.equals(that.width) && color == that.color;
    }
    @Override public int hashCode() { return 31 * width.hashCode() + color; }
}
