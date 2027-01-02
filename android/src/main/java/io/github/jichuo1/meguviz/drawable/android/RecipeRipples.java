// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.annotation.TargetApi;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;

import io.github.jichuo1.meguviz.drawable.core.CornerRadii;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Opt-in factories for standard {@link RippleDrawable} instances backed by {@link RecipeDrawable}
 * with matching ripple masks and convex shape outlines.
 *
 * <p>{@link RecipeDrawable#getOutline(Outline)} deliberately stays empty and transparent to preserve
 * its 1.0.0 contract. Callers that want ripple feedback plus {@code clipToOutline}/elevation outline
 * geometry for built-in convex shapes (rectangles, ellipses, uniform rounded rectangles) should use
 * these helpers instead of hand-writing anonymous {@link RippleDrawable} subclasses.</p>
 *
 * <p>Asymmetric rounded rectangles cannot be represented by API 21 {@link Outline#setRoundRect}: on
 * API 30+ their outline routes through {@link Outline#setPath(Path)} (checked with
 * {@link Outline#canClip()}), while API 21–29 degrade to an empty {@code 0f}-alpha outline; in all
 * cases the ripple mask clips to the exact asymmetric shape. Like {@link RecipeDrawable}, each
 * returned {@link RippleDrawable} is confined to one View on the main thread, fixes its display
 * density at creation (rebuild on foldable/DPI changes), and must never be stored as a value in a
 * {@code WeakHashMap<View, ...>}.</p>
 */
public final class RecipeRipples {
    static final int OUTLINE_EMPTY = 0;
    static final int OUTLINE_RECT = 1;
    static final int OUTLINE_OVAL = 2;
    static final int OUTLINE_ROUND_RECT = 3;

    private static final FillSpec MASK_FILL = FillSpec.solid(0xFFFFFFFF);
    private static final int MASK_CACHE_SIZE = 32;
    private static final AtomicReferenceArray<DrawingRecipe> MASK_CACHE =
            new AtomicReferenceArray<DrawingRecipe>(MASK_CACHE_SIZE);

    private RecipeRipples() {}

    /**
     * Wraps {@code content} in a {@link RippleDrawable} with a matching opaque mask and a convex
     * shape outline resolved at {@code content}'s fixed density.
     *
     * @param content exclusive content drawable (must not be shared with another View)
     * @param rippleColor ripple tint state list
     * @throws NullPointerException if {@code content} or {@code rippleColor} is null
     */
    public static RippleDrawable create(RecipeDrawable content, ColorStateList rippleColor) {
        if (content == null) throw new NullPointerException("content");
        if (rippleColor == null) throw new NullPointerException("rippleColor");
        DrawingRecipe recipe = content.recipe();
        float density = content.density();
        RecipeDrawable mask = new RecipeDrawable(maskRecipe(recipe.shape()), density);
        return new ShapeOutlineRippleDrawable(rippleColor, content, mask, recipe, recipe.shape(), density);
    }

    /** Convenience overload of {@link #create(RecipeDrawable, ColorStateList)} for a single ARGB ripple color. */
    public static RippleDrawable create(RecipeDrawable content, int rippleColor) {
        if (content == null) throw new NullPointerException("content");
        return create(content, ColorStateList.valueOf(rippleColor));
    }

    /**
     * Builds a content {@link RecipeDrawable} and matching opaque mask at {@code density}, wrapped
     * in an outline-aware {@link RippleDrawable}.
     *
     * @param recipe immutable drawing recipe (zero optical insets required)
     * @param density finite, positive display density ({@code DisplayMetrics.density})
     * @param rippleColor ripple tint state list
     * @throws NullPointerException if {@code recipe} or {@code rippleColor} is null
     * @throws IllegalArgumentException if {@code density} is non-finite/non-positive or optical insets are non-zero
     */
    public static RippleDrawable create(DrawingRecipe recipe, float density, ColorStateList rippleColor) {
        if (recipe == null) throw new NullPointerException("recipe");
        if (rippleColor == null) throw new NullPointerException("rippleColor");
        validateDensity(density);
        RecipeDrawable content = new RecipeDrawable(recipe, density);
        RecipeDrawable mask = new RecipeDrawable(maskRecipe(recipe.shape()), density);
        return new ShapeOutlineRippleDrawable(rippleColor, content, mask, recipe, recipe.shape(), density);
    }

    /** Convenience overload of {@link #create(DrawingRecipe, float, ColorStateList)} for a single ARGB ripple color. */
    public static RippleDrawable create(DrawingRecipe recipe, float density, int rippleColor) {
        if (recipe == null) throw new NullPointerException("recipe");
        validateDensity(density);
        return create(recipe, density, ColorStateList.valueOf(rippleColor));
    }

    /**
     * Builds an outline-aware {@link RippleDrawable} for {@code view}, reading the View's resource
     * density once (matching {@link RecipeDrawable#forView(View, DrawingRecipe)}). Rebuild if the
     * View's resource density changes. Call on the View's owner (main) thread.
     *
     * @throws NullPointerException if {@code view}, {@code recipe}, or {@code rippleColor} is null
     * @throws IllegalArgumentException if {@code recipe} has non-zero optical insets
     */
    public static RippleDrawable forView(View view, DrawingRecipe recipe, ColorStateList rippleColor) {
        if (view == null) throw new NullPointerException("view");
        if (recipe == null) throw new NullPointerException("recipe");
        if (rippleColor == null) throw new NullPointerException("rippleColor");
        return create(recipe, view.getResources().getDisplayMetrics().density, rippleColor);
    }

    /** Convenience overload of {@link #forView(View, DrawingRecipe, ColorStateList)} for a single ARGB ripple color. */
    public static RippleDrawable forView(View view, DrawingRecipe recipe, int rippleColor) {
        if (view == null) throw new NullPointerException("view");
        if (recipe == null) throw new NullPointerException("recipe");
        return forView(view, recipe, ColorStateList.valueOf(rippleColor));
    }

    /**
     * Builds a mask-only {@link RippleDrawable} (no content layer) clipped to {@code shape} at
     * {@code density}, with a matching convex outline whose alpha is {@code 0f}. Ideal for View
     * foreground ripples or containers that already draw their own background and want outline
     * clipping without casting an opaque elevation shadow.
     *
     * @throws NullPointerException if {@code shape} or {@code rippleColor} is null
     * @throws IllegalArgumentException if {@code density} is non-finite or non-positive
     */
    public static RippleDrawable maskOnly(ShapeSpec shape, float density, ColorStateList rippleColor) {
        if (shape == null) throw new NullPointerException("shape");
        if (rippleColor == null) throw new NullPointerException("rippleColor");
        validateDensity(density);
        RecipeDrawable mask = new RecipeDrawable(maskRecipe(shape), density);
        return new ShapeOutlineRippleDrawable(rippleColor, null, mask, null, shape, density);
    }

    /** Convenience overload of {@link #maskOnly(ShapeSpec, float, ColorStateList)} for a single ARGB ripple color. */
    public static RippleDrawable maskOnly(ShapeSpec shape, float density, int rippleColor) {
        if (shape == null) throw new NullPointerException("shape");
        validateDensity(density);
        return maskOnly(shape, density, ColorStateList.valueOf(rippleColor));
    }

    /**
     * Builds a mask-only {@link RippleDrawable} for {@code view}'s current resource density (read
     * once; rebuild on density change). Call on the View's owner (main) thread.
     *
     * @throws NullPointerException if {@code view}, {@code shape}, or {@code rippleColor} is null
     */
    public static RippleDrawable maskOnlyForView(View view, ShapeSpec shape, ColorStateList rippleColor) {
        if (view == null) throw new NullPointerException("view");
        if (shape == null) throw new NullPointerException("shape");
        if (rippleColor == null) throw new NullPointerException("rippleColor");
        return maskOnly(shape, view.getResources().getDisplayMetrics().density, rippleColor);
    }

    /** Convenience overload of {@link #maskOnlyForView(View, ShapeSpec, ColorStateList)} for a single ARGB ripple color. */
    public static RippleDrawable maskOnlyForView(View view, ShapeSpec shape, int rippleColor) {
        if (view == null) throw new NullPointerException("view");
        if (shape == null) throw new NullPointerException("shape");
        return maskOnlyForView(view, shape, ColorStateList.valueOf(rippleColor));
    }

    static DrawingRecipe maskRecipe(ShapeSpec shape) {
        if (shape == null) throw new NullPointerException("shape");
        int hash = shape.hashCode();
        int slot = ((hash ^ (hash >>> 16)) * 0x9E3779B9) >>> 27;
        DrawingRecipe cached = MASK_CACHE.get(slot);
        if (cached != null && shape.equals(cached.shape())) {
            return cached;
        }
        DrawingRecipe created = DrawingRecipe.of(shape, MASK_FILL);
        MASK_CACHE.set(slot, created);
        return created;
    }

    static void validateDensity(float density) {
        if (Float.isNaN(density) || Float.isInfinite(density) || density <= 0f) {
            throw new IllegalArgumentException("density must be finite and positive");
        }
    }

    /**
     * Resolves which convex API 21 {@link Outline} primitive represents {@code shape} for the given
     * bounds size, or {@link #OUTLINE_EMPTY} for empty bounds or asymmetric rounded rectangles.
     */
    static int resolveOutlineKind(ShapeSpec shape, float density, float width, float height) {
        if (shape == null || !isValidMetrics(density, width, height)) {
            return OUTLINE_EMPTY;
        }
        switch (shape.kind()) {
            case RECTANGLE:
                return OUTLINE_RECT;
            case ELLIPSE:
                return OUTLINE_OVAL;
            case ROUND_RECT: {
                float radius = resolveOutlineRadius(shape, density, width, height);
                if (radius < 0f) return OUTLINE_EMPTY;
                return radius > 0f ? OUTLINE_ROUND_RECT : OUTLINE_RECT;
            }
            default:
                return OUTLINE_EMPTY;
        }
    }

    /**
     * Resolves a uniform clamped corner radius for {@link ShapeSpec.Kind#ROUND_RECT}, or returns
     * {@code -1f} if the corners are asymmetric or bounds/density are invalid.
     */
    static float resolveOutlineRadius(ShapeSpec shape, float density, float width, float height) {
        if (shape == null || shape.kind() != ShapeSpec.Kind.ROUND_RECT
                || !isValidMetrics(density, width, height)) {
            return -1f;
        }
        Length uniform = shape.uniformRadius();
        if (uniform != null) {
            return clampRadius(resolveComponent(uniform, density, width, height), width, height);
        }
        float first = resolveComponent(shape.radiusAt(0), density, width, height);
        for (int i = 1; i < 8; i++) {
            if (resolveComponent(shape.radiusAt(i), density, width, height) != first) {
                return -1f;
            }
        }
        return clampRadius(first, width, height);
    }

    /**
     * Computes the outline alpha in {@code [0, 1]} for {@code contentRecipe} and drawable alpha.
     * Transparent solid fills, all-transparent stateful fills, and mask-only ripples report
     * {@code 0f} so they clip without casting an opaque elevation shadow.
     */
    static float resolveOutlineAlpha(DrawingRecipe contentRecipe, int drawableAlpha) {
        if (contentRecipe == null || drawableAlpha <= 0) return 0f;
        int clampedAlpha = drawableAlpha > 255 ? 255 : drawableAlpha;
        FillSpec fill = contentRecipe.fill();
        if (fill.kind() == FillSpec.Kind.SOLID) {
            int fillAlpha = fill.color() >>> 24;
            int combined = (fillAlpha * clampedAlpha + 127) / 255;
            return combined / 255f;
        }
        if (fill.kind() == FillSpec.Kind.STATEFUL_SOLID) {
            int maxAlpha = fill.fallbackColor() >>> 24;
            StateColorList stateColors = fill.stateColors();
            int count = stateColors.size();
            for (int i = 0; i < count; i++) {
                int entryAlpha = stateColors.colorAt(i) >>> 24;
                if (entryAlpha > maxAlpha) maxAlpha = entryAlpha;
                if (maxAlpha == 255) break;
            }
            if (maxAlpha == 0) return 0f;
            int combined = (maxAlpha * clampedAlpha + 127) / 255;
            return combined / 255f;
        }
        return clampedAlpha / 255f;
    }

    private static boolean isValidMetrics(float density, float width, float height) {
        return !Float.isNaN(density) && !Float.isInfinite(density) && density > 0f
                && !Float.isNaN(width) && !Float.isNaN(height)
                && !Float.isInfinite(width) && !Float.isInfinite(height)
                && width > 0f && height > 0f;
    }

    /** Populates {@code radiiOut} with normalized asymmetric radii; returns false if any component is NaN. */
    static boolean resolveAsymmetricRadii(ShapeSpec shape, float density, float width, float height, float[] radiiOut) {
        if (shape == null || shape.kind() != ShapeSpec.Kind.ROUND_RECT
                || !isValidMetrics(density, width, height)) {
            return false;
        }
        float edgeCap = Math.max(width, height);
        for (int i = 0; i < 8; i++) {
            float raw = resolveComponent(shape.radiusAt(i), density, width, height);
            if (Float.isNaN(raw)) return false;
            if (Float.isInfinite(raw)) raw = raw > 0f ? edgeCap : 0f;
            radiiOut[i] = raw;
        }
        CornerRadii.normalizeInto(width, height, radiiOut, radiiOut);
        return true;
    }

    private static float resolveComponent(Length length, float density, float width, float height) {
        switch (length.unit()) {
            case PX:
                return length.value();
            case DP:
                return length.value() * density;
            case BOUNDS_FRACTION:
                return length.value() * (length.axis() == Length.Axis.WIDTH ? width : height);
            default:
                return 0f;
        }
    }

    private static float clampRadius(float raw, float width, float height) {
        if (Float.isNaN(raw) || raw <= 0f) return 0f;
        float maxRadius = Math.min(width, height) * 0.5f;
        if (Float.isInfinite(raw) || raw > maxRadius) return maxRadius;
        return raw;
    }

    @TargetApi(30)
    static final class Api30 {
        private Api30() {}

        static boolean setPath(Outline outline, Path path) {
            outline.setPath(path);
            return outline.canClip();
        }
    }

    private static final class ShapeOutlineRippleDrawable extends RippleDrawable {
        private final RecipeDrawable content;
        private final DrawingRecipe contentRecipe;
        private final ShapeSpec shape;
        private final float density;
        private Path outlinePath;
        private float[] outlineRadii;
        private RectF outlineBounds;
        private int lastLeft;
        private int lastTop;
        private int lastRight;
        private int lastBottom;
        private boolean hasOutlinePath;

        ShapeOutlineRippleDrawable(ColorStateList rippleColor, RecipeDrawable content, RecipeDrawable mask,
                DrawingRecipe contentRecipe, ShapeSpec shape, float density) {
            super(rippleColor, content, mask);
            this.content = content;
            this.contentRecipe = contentRecipe;
            this.shape = shape;
            this.density = density;
        }

        @Override public void getOutline(Outline outline) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) {
                hasOutlinePath = false;
                outline.setEmpty();
                outline.setAlpha(0f);
                return;
            }
            float width = (float) ((double) bounds.right - bounds.left);
            float height = (float) ((double) bounds.bottom - bounds.top);
            int kind = resolveOutlineKind(shape, density, width, height);
            switch (kind) {
                case OUTLINE_RECT:
                    outline.setRect(bounds);
                    break;
                case OUTLINE_OVAL:
                    outline.setOval(bounds);
                    break;
                case OUTLINE_ROUND_RECT: {
                    float radius = resolveOutlineRadius(shape, density, width, height);
                    if (radius > 0f) {
                        outline.setRoundRect(bounds, radius);
                    } else {
                        outline.setRect(bounds);
                    }
                    break;
                }
                default:
                    if (Build.VERSION.SDK_INT >= 30 && applyAsymmetricOutline(outline, bounds, width, height)) {
                        break;
                    }
                    outline.setEmpty();
                    outline.setAlpha(0f);
                    return;
            }
            int drawableAlpha = content != null ? content.getAlpha() : 0;
            outline.setAlpha(resolveOutlineAlpha(contentRecipe, drawableAlpha));
        }

        private boolean applyAsymmetricOutline(Outline outline, Rect bounds, float width, float height) {
            if (shape.kind() != ShapeSpec.Kind.ROUND_RECT
                    || (float) bounds.right <= (float) bounds.left
                    || (float) bounds.bottom <= (float) bounds.top) {
                hasOutlinePath = false;
                return false;
            }
            if (!hasOutlinePath || bounds.left != lastLeft || bounds.top != lastTop
                    || bounds.right != lastRight || bounds.bottom != lastBottom) {
                if (outlineRadii == null) {
                    outlineRadii = new float[8];
                }
                if (!resolveAsymmetricRadii(shape, density, width, height, outlineRadii)) {
                    hasOutlinePath = false;
                    return false;
                }
                if (outlinePath == null) {
                    outlinePath = new Path();
                    outlineBounds = new RectF();
                } else {
                    outlinePath.reset();
                }
                outlineBounds.set(bounds);
                outlinePath.addRoundRect(outlineBounds, outlineRadii, Path.Direction.CW);
                lastLeft = bounds.left;
                lastTop = bounds.top;
                lastRight = bounds.right;
                lastBottom = bounds.bottom;
                hasOutlinePath = true;
            }
            return Api30.setPath(outline, outlinePath);
        }
    }
}
