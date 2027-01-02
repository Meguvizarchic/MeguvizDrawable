// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

import io.github.jichuo1.meguviz.drawable.core.CornerRadii;
import io.github.jichuo1.meguviz.drawable.core.StateMatcher;
import io.github.jichuo1.meguviz.drawable.core.StateMatcherCache;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.LayoutMetrics;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import io.github.jichuo1.meguviz.drawable.model.StateSpec;
import io.github.jichuo1.meguviz.drawable.model.StrokeSpec;

import java.util.Arrays;

/**
 * A static, software-capable {@link Drawable} for built-in {@link DrawingRecipe} shapes.
 *
 * <p><b>Ownership &amp; threading:</b> {@link DrawingRecipe} values are immutable and safe to share
 * across threads and Views, but each {@code RecipeDrawable} owns mutable {@link Paint}/{@link Path}
 * state and must be used exclusively by one host View on its owner (main) thread. Never store a
 * {@code RecipeDrawable} as a value in a {@code WeakHashMap<View, ...>} keyed by its host View:
 * the platform attaches the View as {@link Drawable.Callback}, creating a strong reference cycle
 * that prevents garbage collection.</p>
 *
 * <p><b>Fast paths:</b> uniform rounded rectangles ({@link ShapeSpec#roundRect(Length)} or eight
 * equal components) draw directly with {@link Canvas#drawRoundRect} without allocating a
 * {@code float[8]} or {@link Path}; recipes without a stroke skip creating a stroke {@link Paint};
 * stateful fills with more than one rule lazily acquire a shared compiled table from
 * {@link StateMatcherCache#shared()} on the first state change (and if ineligible with at most 64
 * distinct IDs, promote a {@code ConstantState}-shared bitmask {@link StateMatcher.PreparedMatcher}
 * starting on the second state change); {@link #draw(Canvas)} itself allocates nothing.</p>
 *
 * <p><b>Limits &amp; outline:</b> non-zero optical insets in {@link LayoutMetrics} are rejected at
 * construction, and strokes wider than or equal to the bounds throw in {@link #onBoundsChange}.
 * {@link #getOutline(Outline)} intentionally stays empty with {@code 0f} alpha to preserve the
 * 1.0.0 contract; use {@link RecipeRipples} when you need ripple feedback with convex
 * {@code clipToOutline}/elevation outlines.</p>
 */
public final class RecipeDrawable extends Drawable {
    private static final int MAX_BITMASK_IDS = 64;
    private static final byte MATCHER_UNRESOLVED = 0;
    private static final byte MATCHER_RESOLVED = 1;
    private static final byte MATCHER_DIRECT_ONLY = 2;

    private final DrawingRecipe recipe;
    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint;
    private final RectF shapeBounds = new RectF();
    private Path roundedPath;
    private float[] radius;
    private float uniformRx;
    private float uniformRy;
    private boolean hasGeometry;
    private boolean uniformRadius;
    private float strokeWidth;
    private int alpha;
    private int fillPaintAlpha;
    private int strokePaintAlpha;
    private int currentFillColor;
    private ColorFilter explicitFilter;
    private ColorStateList tint;
    private PorterDuff.Mode tintMode;
    private ColorFilter tintFilter;
    private int tintColor;
    private PorterDuffColorFilter cachedTintFilter;
    private int cachedTintColor;
    private PorterDuff.Mode cachedTintMode;
    private PorterDuffColorFilter altTintFilter;
    private int altTintColor;
    private PorterDuff.Mode altTintMode;
    private int[] gradientColors;
    private float[] gradientStops;
    private LinearGradient gradientShader;
    private float gradStartX;
    private float gradStartY;
    private float gradEndX;
    private float gradEndY;
    private boolean hasGradientShader;
    /** Owner-thread memo of the compiled state matcher; null means "not resolved yet" or "use direct". */
    private StateMatcher.PreparedMatcher stateMatcher;
    private boolean stateMatcherResolved;
    private boolean stateMatcherDeferred;
    private MatcherCell sharedMatcher;

    /**
     * Creates a drawable for {@code recipe} at a fixed display {@code density}. Construct a new
     * instance if the host View's density changes (e.g. foldable/display switch), or use
     * {@link #forView(View, DrawingRecipe)} to read the View's current resource density.
     *
     * @param recipe immutable recipe to render; must have zero optical insets
     * @param density finite, positive display density ({@code DisplayMetrics.density})
     * @throws NullPointerException if {@code recipe} is null
     * @throws IllegalArgumentException if {@code density} is non-finite/non-positive or optical insets are non-zero
     */
    public RecipeDrawable(DrawingRecipe recipe, float density) {
        this(recipe, density, 255, PorterDuff.Mode.SRC_IN, 0, null);
    }

    private RecipeDrawable(DrawingRecipe recipe, float density, int alpha, PorterDuff.Mode tintMode,
            int configurations, MatcherCell sharedMatcher) {
        if (recipe == null) throw new NullPointerException("recipe");
        if (Float.isNaN(density) || Float.isInfinite(density) || density <= 0f) {
            throw new IllegalArgumentException("density must be finite and positive");
        }
        LayoutMetrics metrics = recipe.metrics();
        if (metrics.opticalInsetLeft() != 0 || metrics.opticalInsetTop() != 0
                || metrics.opticalInsetRight() != 0 || metrics.opticalInsetBottom() != 0) {
            throw new IllegalArgumentException("optical insets are not supported by this backend");
        }
        this.recipe = recipe;
        this.density = density;
        this.alpha = alpha;
        this.tintMode = tintMode;
        this.sharedMatcher = sharedMatcher;
        if (configurations != 0) setChangingConfigurations(configurations);
        fillPaint.setStyle(Paint.Style.FILL);
        StrokeSpec stroke = recipe.stroke();
        if (stroke != null) {
            Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
            sp.setStyle(Paint.Style.STROKE);
            sp.setColor(stroke.color());
            this.strokePaint = sp;
        } else {
            this.strokePaint = null;
        }
        // Resolve the initial empty state directly so construction and ConstantState.newDrawable()
        // never pay state-table compilation cost unless the drawable actually changes state.
        currentFillColor = resolveFillColor(false);
        applyFillColorAndAlpha();
        applyStrokeAlpha();
    }

    /**
     * A drawable for {@code view}, at the density of the View's own resources: exactly
     * {@code new RecipeDrawable(recipe, view.getResources().getDisplayMetrics().density)}.
     *
     * <p>The density is read once, here; as with the constructor, the instance does not follow a later
     * density change. Nothing is installed or remembered: hand the result to
     * {@code view.setBackground}, or to a slot from {@link ViewSlots}. Call it on the View's thread.</p>
     */
    public static RecipeDrawable forView(View view, DrawingRecipe recipe) {
        if (view == null) throw new NullPointerException("view");
        return new RecipeDrawable(recipe, view.getResources().getDisplayMetrics().density);
    }

    public DrawingRecipe recipe() { return recipe; }

    /** Package-private for {@link RecipeRipples}; fixed for the lifetime of this instance. */
    float density() { return density; }

    @Override public void draw(Canvas canvas) {
        if (!hasGeometry || !isVisible()) return;
        boolean hasFilter = explicitFilter != null || tintFilter != null;
        if (fillPaintAlpha != 0 || hasFilter) {
            drawShape(canvas, fillPaint);
        }
        if (strokePaint != null && strokeWidth > 0f && (strokePaintAlpha != 0 || hasFilter)) {
            drawShape(canvas, strokePaint);
        }
    }

    private void drawShape(Canvas canvas, Paint paint) {
        switch (recipe.shape().kind()) {
            case RECTANGLE: canvas.drawRect(shapeBounds, paint); break;
            case ELLIPSE: canvas.drawOval(shapeBounds, paint); break;
            case ROUND_RECT:
                if (uniformRadius) {
                    if (uniformRx == 0f || uniformRy == 0f) {
                        canvas.drawRect(shapeBounds, paint);
                    } else {
                        canvas.drawRoundRect(shapeBounds, uniformRx, uniformRy, paint);
                    }
                } else {
                    canvas.drawPath(roundedPath, paint);
                }
                break;
            default: throw new AssertionError("unsupported shape");
        }
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float width = (float) ((double) bounds.right - bounds.left);
        float height = (float) ((double) bounds.bottom - bounds.top);
        hasGeometry = false;
        if (roundedPath != null) roundedPath.reset();
        if (width <= 0f || height <= 0f) {
            if (fillPaint.getShader() != null) fillPaint.setShader(null);
            return;
        }
        try {
            if ((float) bounds.right <= (float) bounds.left || (float) bounds.bottom <= (float) bounds.top) {
                throw new IllegalArgumentException("bounds collapse at Canvas float precision");
            }

            StrokeSpec stroke = recipe.stroke();
            float nextStrokeWidth = stroke == null ? 0f : resolve(stroke.width(), width, height);
            if (nextStrokeWidth >= width || nextStrokeWidth >= height) {
                throw new IllegalArgumentException("stroke is too wide for these bounds");
            }
            float inset = nextStrokeWidth / 2f;
            shapeBounds.set(bounds.left + inset, bounds.top + inset,
                    bounds.right - inset, bounds.bottom - inset);
            if (shapeBounds.width() <= 0f || shapeBounds.height() <= 0f) {
                throw new IllegalArgumentException("shape bounds collapse at Canvas float precision");
            }
            strokeWidth = nextStrokeWidth;
            if (strokePaint != null) strokePaint.setStrokeWidth(nextStrokeWidth);

            ShapeSpec shape = recipe.shape();
            if (shape.kind() == ShapeSpec.Kind.ROUND_RECT) {
                Length uniformLen = shape.uniformRadius();
                if (uniformLen != null) {
                    float r = normalizeUniformRadius(shapeBounds.width(), shapeBounds.height(),
                            resolve(uniformLen, width, height));
                    uniformRadius = true;
                    uniformRx = r;
                    uniformRy = r;
                } else {
                    float[] buf = this.radius;
                    if (buf == null) {
                        buf = new float[8];
                        this.radius = buf;
                    }
                    for (int i = 0; i < 8; i++) buf[i] = resolve(shape.radiusAt(i), width, height);
                    CornerRadii.normalizeInto(shapeBounds.width(), shapeBounds.height(), buf, buf);
                    float rx0 = buf[0];
                    float ry0 = buf[1];
                    boolean uniform = true;
                    for (int i = 2; i < 8; i += 2) {
                        if (buf[i] != rx0 || buf[i + 1] != ry0) {
                            uniform = false;
                            break;
                        }
                    }
                    uniformRadius = uniform;
                    if (uniform) {
                        uniformRx = rx0;
                        uniformRy = ry0;
                    } else {
                        if (roundedPath == null) roundedPath = new Path();
                        roundedPath.addRoundRect(shapeBounds, buf, Path.Direction.CW);
                    }
                }
            }
            FillSpec fill = recipe.fill();
            if (fill.kind() == FillSpec.Kind.LINEAR_GRADIENT) {
                float startX = gradientCoordinate(bounds.left, fill.startX(), width);
                float startY = gradientCoordinate(bounds.top, fill.startY(), height);
                float endX = gradientCoordinate(bounds.left, fill.endX(), width);
                float endY = gradientCoordinate(bounds.top, fill.endY(), height);
                if (startX == endX && startY == endY) {
                    throw new IllegalArgumentException("gradient endpoints collapse at these bounds");
                }
                if (!hasGradientShader || startX != gradStartX || startY != gradStartY
                        || endX != gradEndX || endY != gradEndY) {
                    if (gradientColors == null) {
                        gradientColors = fill.colors();
                        gradientStops = fill.stops();
                    }
                    gradientShader = new LinearGradient(startX, startY, endX, endY,
                            gradientColors, gradientStops, Shader.TileMode.CLAMP);
                    gradStartX = startX;
                    gradStartY = startY;
                    gradEndX = endX;
                    gradEndY = endY;
                    hasGradientShader = true;
                    fillPaint.setShader(gradientShader);
                } else if (fillPaint.getShader() != gradientShader) {
                    fillPaint.setShader(gradientShader);
                }
            }
            hasGeometry = true;
        } catch (RuntimeException failure) {
            if (fillPaint.getShader() != null) fillPaint.setShader(null);
            throw failure;
        } catch (Error failure) {
            if (fillPaint.getShader() != null) fillPaint.setShader(null);
            throw failure;
        }
    }

    /** Matches {@link CornerRadii#normalizeInto} bit-for-bit for eight identical corner radii without arrays. */
    private static float normalizeUniformRadius(float width, float height, float raw) {
        if (raw <= 0f) return 0f;
        double edge = Math.min(width, height);
        double sum = (double) raw + raw;
        double scale = sum > 0.0 ? Math.min(1.0, edge / sum) : 1.0;
        if (scale < 1.0) {
            float scaled = (float) (raw * scale);
            double sum2 = (double) scaled + scaled;
            double correction = sum2 > 0.0 ? Math.min(1.0, edge / sum2) : 1.0;
            if (correction < 1.0) {
                float adjusted = (float) (scaled * correction);
                scaled = adjusted > 0f ? Math.nextAfter(adjusted, 0.0) : 0f;
            }
            return scaled > 0f ? scaled : 0f;
        }
        return raw;
    }

    private static float gradientCoordinate(int origin, float fraction, float extent) {
        double coordinate = (double) origin + (double) fraction * extent;
        float result = (float) coordinate;
        if (Float.isNaN(result) || Float.isInfinite(result)) {
            throw new IllegalArgumentException("gradient coordinate is not finite at these bounds");
        }
        return result;
    }

    private float resolve(Length length, float width, float height) {
        float value;
        switch (length.unit()) {
            case PX: value = length.value(); break;
            case DP: value = length.value() * density; break;
            case BOUNDS_FRACTION:
                value = length.value() * (length.axis() == Length.Axis.WIDTH ? width : height);
                break;
            default: throw new AssertionError("unsupported unit");
        }
        if (Float.isInfinite(value) || Float.isNaN(value)) {
            throw new IllegalArgumentException("resolved geometry is not finite");
        }
        return value;
    }

    @Override public void setAlpha(int alpha) {
        if (alpha < 0 || alpha > 255) throw new IllegalArgumentException("alpha must be in [0,255]");
        if (this.alpha != alpha) {
            this.alpha = alpha;
            applyFillAlpha();
            applyStrokeAlpha();
            invalidateSelf();
        }
    }
    @Override public int getAlpha() { return alpha; }

    @Override public void setColorFilter(ColorFilter filter) {
        if (explicitFilter != filter) {
            explicitFilter = filter;
            applyColorFilters();
            invalidateSelf();
        }
    }
    @Override public ColorFilter getColorFilter() { return explicitFilter; }
    @Override public void setTintList(ColorStateList tint) {
        // Re-setting the same instance cannot change anything; skip the refresh and the redraw.
        if (this.tint != tint) {
            this.tint = tint;
            updateTint();
            invalidateSelf();
        }
    }
    @Override public void setTint(int color) { setTintList(ColorStateList.valueOf(color)); }
    @Override public void setTintMode(PorterDuff.Mode mode) {
        if (tintMode != mode) {
            tintMode = mode;
            updateTint();
            invalidateSelf();
        }
    }
    @Override public boolean isStateful() {
        return recipe.fill().kind() == FillSpec.Kind.STATEFUL_SOLID || (tint != null && tint.isStateful());
    }
    /** Copies caller input before the framework stores or compares it. */
    @Override public boolean setState(int[] stateSet) {
        if (stateSet == null) throw new NullPointerException("stateSet");
        if (Arrays.equals(super.getState(), stateSet)) return false;
        return super.setState(stateSet.clone());
    }
    /** The framework retains its state array, so never expose that array to callers. */
    @Override public int[] getState() { return super.getState().clone(); }
    @Override protected boolean onStateChange(int[] state) {
        boolean statefulFill = recipe.fill().kind() == FillSpec.Kind.STATEFUL_SOLID;
        boolean statefulTint = tint != null && tint.isStateful();
        if (!statefulFill && !statefulTint) return false;
        boolean fillChanged = false;
        if (statefulFill) {
            int nextFill = resolveFillColor(true);
            if (nextFill != currentFillColor) {
                currentFillColor = nextFill;
                applyFillColorAndAlpha();
                fillChanged = true;
            }
        }
        boolean tintChanged = false;
        if (statefulTint) {
            int nextTintColor = tint.getColorForState(state, tint.getDefaultColor());
            if (tintMode != null && tintColor != nextTintColor) {
                tintColor = nextTintColor;
                tintFilter = obtainTintFilter(tintColor, tintMode);
                if (explicitFilter == null) {
                    applyColorFilters();
                    tintChanged = true;
                }
            }
        }
        boolean changed = fillChanged || tintChanged;
        if (changed) invalidateSelf();
        return changed;
    }
    private void updateTint() {
        tintColor = tint == null ? 0 : tint.getColorForState(super.getState(), tint.getDefaultColor());
        tintFilter = tint == null || tintMode == null ? null : obtainTintFilter(tintColor, tintMode);
        applyColorFilters();
    }
    private PorterDuffColorFilter obtainTintFilter(int color, PorterDuff.Mode mode) {
        if (cachedTintFilter != null && cachedTintColor == color && cachedTintMode == mode) {
            return cachedTintFilter;
        }
        if (altTintFilter != null && altTintColor == color && altTintMode == mode) {
            return altTintFilter;
        }
        PorterDuffColorFilter created = new PorterDuffColorFilter(color, mode);
        altTintFilter = cachedTintFilter;
        altTintColor = cachedTintColor;
        altTintMode = cachedTintMode;
        cachedTintFilter = created;
        cachedTintColor = color;
        cachedTintMode = mode;
        return created;
    }
    private int resolveFillColor(boolean allowPrepare) {
        FillSpec fill = recipe.fill();
        if (fill.kind() == FillSpec.Kind.SOLID) {
            return fill.color();
        }
        if (fill.kind() == FillSpec.Kind.STATEFUL_SOLID) {
            int[] state = super.getState();
            int index;
            if (allowPrepare) {
                StateMatcher.PreparedMatcher prepared = stateMatcher();
                index = prepared == null
                        ? StateMatcher.matchIndex(fill.stateColors(), state)
                        : prepared.matchIndex(state);
            } else {
                index = StateMatcher.matchIndex(fill.stateColors(), state);
            }
            return index < 0 ? fill.fallbackColor() : fill.stateColors().colorAt(index);
        }
        return Color.WHITE;
    }
    private void applyFillColorAndAlpha() {
        fillPaint.setColor(currentFillColor);
        applyFillAlpha();
    }
    private void applyFillAlpha() {
        fillPaintAlpha = multipliedAlpha(Color.alpha(currentFillColor), alpha);
        fillPaint.setAlpha(fillPaintAlpha);
    }
    private void applyStrokeAlpha() {
        if (strokePaint != null) {
            strokePaintAlpha = multipliedAlpha(Color.alpha(recipe.stroke().color()), alpha);
            strokePaint.setAlpha(strokePaintAlpha);
        }
    }
    private void applyColorFilters() {
        ColorFilter filter = explicitFilter != null ? explicitFilter : tintFilter;
        fillPaint.setColorFilter(filter);
        if (strokePaint != null) strokePaint.setColorFilter(filter);
    }
    private static int multipliedAlpha(int first, int second) { return (first * second + 127) / 255; }

    /**
     * Resolves the state matcher lazily on stateful lookups after construction.
     *
     * <ul>
     *   <li>Rule lists with {@code size() <= 1} short-circuit directly without touching
     *       {@link StateMatcherCache#shared()}.</li>
     *   <li>Larger lists query {@link StateMatcherCache#shared()} on the first state change (or
     *       reuse a matcher already stored in the {@code ConstantState}-shared cell).</li>
     *   <li>When {@link StateMatcherCache#shared()} returns {@code null} and at most 64 distinct
     *       condition IDs are reachable, the second state change promotes a standalone
     *       {@link StateMatcher#prepare(StateColorList)} instance into the shared cell (never
     *       constructing a {@code MODE_DIRECT} wrapper).</li>
     * </ul>
     */
    private StateMatcher.PreparedMatcher stateMatcher() {
        if (stateMatcherResolved) return stateMatcher;
        StateColorList rules = recipe.fill().stateColors();
        if (rules.size() <= 1) {
            stateMatcherResolved = true;
            return null;
        }
        MatcherCell cell = sharedMatcher;
        if (cell != null) {
            StateMatcher.PreparedMatcher existing = cell.matcher;
            if (existing != null) {
                stateMatcher = existing;
                stateMatcherResolved = true;
                return existing;
            }
            if (cell.state == MATCHER_DIRECT_ONLY) {
                stateMatcherResolved = true;
                return null;
            }
        }
        if (!stateMatcherDeferred) {
            StateMatcher.PreparedMatcher cached = StateMatcherCache.shared().acquire(rules);
            if (cached != null) {
                stateMatcher = cached;
                stateMatcherResolved = true;
                if (cell != null) {
                    synchronized (cell) {
                        if (cell.matcher == null) {
                            cell.matcher = cached;
                            cell.state = MATCHER_RESOLVED;
                        }
                    }
                }
                return cached;
            }
            stateMatcherDeferred = true;
            return null;
        }
        cell = ensureSharedMatcher();
        if (cell == null) {
            stateMatcherResolved = true;
            return null;
        }
        synchronized (cell) {
            if (cell.matcher != null) {
                stateMatcher = cell.matcher;
                stateMatcherResolved = true;
                return cell.matcher;
            }
            if (cell.state == MATCHER_DIRECT_ONLY) {
                stateMatcherResolved = true;
                return null;
            }
            if (fitsBitmaskMatcher(rules)) {
                StateMatcher.PreparedMatcher promoted = StateMatcher.prepare(rules);
                cell.matcher = promoted;
                cell.state = MATCHER_RESOLVED;
                stateMatcher = promoted;
                stateMatcherResolved = true;
                return promoted;
            }
            cell.state = MATCHER_DIRECT_ONLY;
            stateMatcherResolved = true;
            return null;
        }
    }

    private MatcherCell ensureSharedMatcher() {
        FillSpec fill = recipe.fill();
        if (fill.kind() != FillSpec.Kind.STATEFUL_SOLID || fill.stateColors().size() <= 1) {
            return null;
        }
        MatcherCell cell = sharedMatcher;
        if (cell == null) {
            cell = new MatcherCell();
            if (stateMatcherResolved && stateMatcher != null) {
                cell.matcher = stateMatcher;
                cell.state = MATCHER_RESOLVED;
            }
            sharedMatcher = cell;
        }
        return cell;
    }

    /** Matches {@code StateMatcher.PreparedMatcher.buildBitmaskPlan} reachability so {@code MODE_DIRECT} is never created. */
    private static boolean fitsBitmaskMatcher(StateColorList rules) {
        int count = rules.size();
        int[] ids = new int[MAX_BITMASK_IDS];
        int distinct = 0;
        for (int i = 0; i < count; i++) {
            StateSpec spec = rules.specAt(i);
            int specSize = spec.size();
            if (isContradictorySpec(spec, specSize)) {
                continue;
            }
            boolean empty = true;
            for (int j = 0; j < specSize; j++) {
                int condition = spec.conditionAt(j);
                if (condition == 0) break;
                empty = false;
                int id = condition > 0 ? condition : -condition;
                boolean seen = false;
                for (int k = 0; k < distinct; k++) {
                    if (ids[k] == id) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    if (distinct == MAX_BITMASK_IDS) {
                        return false;
                    }
                    ids[distinct++] = id;
                }
            }
            if (empty) {
                break;
            }
        }
        return true;
    }

    private static boolean isContradictorySpec(StateSpec spec, int specSize) {
        for (int i = 0; i < specSize; i++) {
            int a = spec.conditionAt(i);
            if (a == 0) break;
            int negA = -a;
            for (int j = i + 1; j < specSize; j++) {
                int b = spec.conditionAt(j);
                if (b == 0) break;
                if (b == negA) return true;
            }
        }
        return false;
    }

    /** Shared immutable-matcher holder carried by {@link RecipeState} across clones. */
    private static final class MatcherCell {
        volatile StateMatcher.PreparedMatcher matcher;
        volatile byte state = MATCHER_UNRESOLVED;
    }

    /**
     * Conservative by design. The current Android API reference marks
     * {@code Drawable.getOpacity()} as deprecated and "no longer used in graphics optimisations",
     * so on recent platforms a dynamic value cannot buy a faster draw path. On older platforms
     * (this module's minSdk is 21) a host may still query opacity once when choosing a window
     * background format; alpha, tint, ColorFilter, state and gradient all change coverage at
     * runtime, so returning OPAQUE for any of those combinations risks stale pixels behind this
     * drawable. Keeping the conservative answer therefore avoids both a wrong optimisation and a
     * rendering change for 1.0.0 consumers. This is a contract-level argument, not a measured
     * device result: the deprecation wording comes from the API reference page and no API 21-28
     * device matrix has been run. An opt-in opaque hint would need that matrix plus an ABI update.
     */
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    /**
     * Captures the immutable recipe and reconstructible appearance, never the
     * owner's bounds, state, level, callback or mutable drawing objects.
     * Arbitrary filters and tint cannot be safely reconstructed here.
     */
    @Override public ConstantState getConstantState() {
        if (explicitFilter != null || tint != null) return null;
        return new RecipeState(recipe, density, alpha, tintMode, getChangingConfigurations(), ensureSharedMatcher());
    }

    /** This drawable already owns all mutable runtime objects independently. */
    @Override public Drawable mutate() { return this; }

    private static final class RecipeState extends ConstantState {
        private final DrawingRecipe recipe;
        private final float density;
        private final int alpha;
        private final PorterDuff.Mode tintMode;
        private final int configurations;
        private final MatcherCell sharedMatcher;

        RecipeState(DrawingRecipe recipe, float density, int alpha, PorterDuff.Mode tintMode,
                int configurations, MatcherCell sharedMatcher) {
            this.recipe = recipe;
            this.density = density;
            this.alpha = alpha;
            this.tintMode = tintMode;
            this.configurations = configurations;
            this.sharedMatcher = sharedMatcher;
        }

        @Override public Drawable newDrawable() {
            return new RecipeDrawable(recipe, density, alpha, tintMode, configurations, sharedMatcher);
        }

        @Override public int getChangingConfigurations() { return configurations; }
    }

    @Override public int getIntrinsicWidth() { return recipe.metrics().intrinsicWidth(); }
    @Override public int getIntrinsicHeight() { return recipe.metrics().intrinsicHeight(); }
    @Override public int getMinimumWidth() { return recipe.metrics().minimumWidth(); }
    @Override public int getMinimumHeight() { return recipe.metrics().minimumHeight(); }
    @Override public boolean getPadding(Rect padding) {
        LayoutMetrics m = recipe.metrics();
        padding.set(m.paddingLeft(), m.paddingTop(), m.paddingRight(), m.paddingBottom());
        return (m.paddingLeft() | m.paddingTop() | m.paddingRight() | m.paddingBottom()) != 0;
    }
    /**
     * Intentionally reports an empty, zero-alpha outline to preserve the 1.0.0 visual contract
     * across alpha, tint, gradient, and color-filter changes. Callers needing {@code clipToOutline}
     * or elevation shadows for built-in convex shapes should use {@link RecipeRipples} or attach a
     * container {@code ViewOutlineProvider}.
     */
    @Override public void getOutline(Outline outline) {
        outline.setEmpty();
        // Alpha and color filters can change actual coverage; do not claim opacity.
        outline.setAlpha(0f);
    }
}
