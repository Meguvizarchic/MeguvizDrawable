// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

/**
 * Immutable, value-comparable drawing recipe for one built-in shape with a fill, optional centered
 * stroke, and fixed {@link LayoutMetrics}.
 *
 * <p>Safe to share across threads and hoist into {@code static final} constants; {@link #hashCode()}
 * is lazily cached and deterministic across processes. Prefer {@link #of(ShapeSpec, FillSpec)} or
 * {@link #of(ShapeSpec, FillSpec, StrokeSpec)} over passing {@link LayoutMetrics#unspecified()} to
 * the 4-argument constructor to avoid allocating an extra {@link LayoutMetrics} or intermediate
 * recipe.</p>
 */
public final class DrawingRecipe {
    private final ShapeSpec shape;
    private final FillSpec fill;
    private final StrokeSpec stroke;
    private final LayoutMetrics metrics;
    /** Private, so identity never leaks into the public API (unlike a shared unspecified() singleton). */
    private static final LayoutMetrics DEFAULT_METRICS =
            new LayoutMetrics(-1, -1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    /** Lazily cached {@link #hashCode()}; 0 means not computed yet (the String idiom, benign race). */
    private int hash;

    /**
     * Full constructor for recipes with custom {@link LayoutMetrics}. For default unspecified
     * metrics, prefer {@link #of(ShapeSpec, FillSpec)} or {@link #of(ShapeSpec, FillSpec, StrokeSpec)}.
     *
     * @param stroke optional centered stroke, or {@code null} for no stroke
     * @throws NullPointerException if {@code shape}, {@code fill}, or {@code metrics} is null
     */
    public DrawingRecipe(ShapeSpec shape, FillSpec fill, StrokeSpec stroke, LayoutMetrics metrics) {
        if (shape == null || fill == null || metrics == null) {
            throw new NullPointerException("shape, fill and metrics are required");
        }
        this.shape = shape;
        this.fill = fill;
        this.stroke = stroke;
        this.metrics = metrics;
    }
    /**
     * Fast path for shape and fill only: no stroke and {@link LayoutMetrics#unspecified() unspecified}
     * metrics. Equal to {@code new DrawingRecipe(shape, fill, null, LayoutMetrics.unspecified())} and
     * allocates nothing beyond the returned recipe. The default metrics is a private constant,
     * equal by value but not by identity to {@link LayoutMetrics#unspecified()}.
     */
    public static DrawingRecipe of(ShapeSpec shape, FillSpec fill) {
        return new DrawingRecipe(shape, fill, null, DEFAULT_METRICS);
    }
    /**
     * Single-allocation fast path for shape, fill, and optional stroke with
     * {@link LayoutMetrics#unspecified() unspecified} metrics. Equal to
     * {@code of(shape, fill).withStroke(stroke)} without allocating an intermediate recipe.
     */
    public static DrawingRecipe of(ShapeSpec shape, FillSpec fill, StrokeSpec stroke) {
        return new DrawingRecipe(shape, fill, stroke, DEFAULT_METRICS);
    }
    /**
     * Returns a recipe equal to this one with {@code stroke} ({@code null} removes the stroke),
     * returning {@code this} without allocation if the stroke is unchanged. This recipe is immutable.
     */
    public DrawingRecipe withStroke(StrokeSpec stroke) {
        if (this.stroke == stroke || (this.stroke != null && this.stroke.equals(stroke))) {
            return this;
        }
        return new DrawingRecipe(shape, fill, stroke, metrics);
    }
    /**
     * Returns a recipe equal to this one with {@code metrics}, returning {@code this} without
     * allocation if the metrics are unchanged. This recipe is immutable.
     *
     * @throws NullPointerException if {@code metrics} is null
     */
    public DrawingRecipe withMetrics(LayoutMetrics metrics) {
        if (metrics == null) {
            throw new NullPointerException("shape, fill and metrics are required");
        }
        if (this.metrics == metrics || this.metrics.equals(metrics)) {
            return this;
        }
        return new DrawingRecipe(shape, fill, stroke, metrics);
    }
    public ShapeSpec shape() { return shape; }
    public FillSpec fill() { return fill; }
    /** Returns null when there is no stroke. */
    public StrokeSpec stroke() { return stroke; }
    public LayoutMetrics metrics() { return metrics; }
    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof DrawingRecipe)) return false;
        DrawingRecipe that = (DrawingRecipe) other;
        if (hash != 0 && that.hash != 0 && hash != that.hash) return false;
        return (stroke == null ? that.stroke == null : stroke.equals(that.stroke))
                && metrics.equals(that.metrics)
                && shape.equals(that.shape)
                && fill.equals(that.fill);
    }
    @Override public int hashCode() {
        int cached = this.hash;
        if (cached != 0) return cached;
        int hash = 31 * shape.hashCode() + fill.hashCode();
        hash = 31 * hash + (stroke == null ? 0 : stroke.hashCode());
        hash = 31 * hash + metrics.hashCode();
        this.hash = hash;
        return hash;
    }
}
