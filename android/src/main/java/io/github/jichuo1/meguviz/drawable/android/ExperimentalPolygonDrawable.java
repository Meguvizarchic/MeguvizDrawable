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
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import io.github.jichuo1.meguviz.drawable.spi.ShapeCapabilities;
import io.github.jichuo1.meguviz.drawable.spi.ShapePlanView;
import io.github.jichuo1.meguviz.drawable.spi.ShapeProviderRegistry;

/**
 * Experimental software-capable polygon adapter. Each instance owns its Path
 * and Paint, copies the supplied view, and uses nonzero winding fill. This
 * narrow adapter supports solid fill and fixed unspecified layout metrics;
 * it does not provide tint, stroke, outline, dynamic metrics or ConstantState.
 */
public final class ExperimentalPolygonDrawable extends Drawable {
    private final float[] vertices;
    private final int color;
    private final Path path = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int alpha = 255;
    private int paintAlpha;
    private ColorFilter colorFilter;
    private boolean hasGeometry;

    /**
     * A registry builder that already offers what this drawable provides
     * ({@link ShapeCapabilities#CANVAS_SOFTWARE}), so providers requiring it are
     * supported and providers requiring anything else take their fallbacks.
     */
    public static ShapeProviderRegistry.Builder registryBuilder(int maxProviders, int maxVerticesPerPlan) {
        return new ShapeProviderRegistry.Builder(maxProviders, maxVerticesPerPlan)
                .offer(ShapeCapabilities.CANVAS_SOFTWARE);
    }

    public ExperimentalPolygonDrawable(ShapePlanView plan, int color) {
        if (plan == null) throw new NullPointerException("plan");
        if (plan.schemaVersion() != 1) throw new IllegalArgumentException("unsupported polygon schema");
        int count = plan.vertexCount();
        if (count < 3 || count > 4096) throw new IllegalArgumentException("polygon vertex count out of range");
        vertices = new float[count * 2];
        for (int i = 0; i < count; i++) {
            float x = plan.xAt(i), y = plan.yAt(i);
            if (Float.isNaN(x) || Float.isNaN(y) || Float.isInfinite(x) || Float.isInfinite(y)
                    || x < 0 || x > 1 || y < 0 || y > 1) throw new IllegalArgumentException("invalid polygon vertex");
            vertices[2 * i] = x;
            vertices[2 * i + 1] = y;
        }
        this.color = color;
        paint.setStyle(Paint.Style.FILL);
        updatePaint();
    }

    @Override protected void onBoundsChange(Rect bounds) {
        hasGeometry = false;
        path.reset();
        float width = (float) ((double) bounds.right - bounds.left);
        float height = (float) ((double) bounds.bottom - bounds.top);
        if (width <= 0 || height <= 0) return;
        if ((float) bounds.right <= (float) bounds.left || (float) bounds.bottom <= (float) bounds.top) {
            throw new IllegalArgumentException("bounds collapse at Canvas float precision");
        }
        path.moveTo(coordinate(bounds.left, vertices[0], width), coordinate(bounds.top, vertices[1], height));
        for (int i = 2; i < vertices.length; i += 2) {
            path.lineTo(coordinate(bounds.left, vertices[i], width), coordinate(bounds.top, vertices[i + 1], height));
        }
        path.close();
        hasGeometry = true;
    }

    private static float coordinate(int origin, float fraction, float extent) {
        float result = (float) ((double) origin + (double) fraction * extent);
        if (Float.isNaN(result) || Float.isInfinite(result)) {
            throw new IllegalArgumentException("polygon vertex coordinate is not finite at these bounds");
        }
        return result;
    }

    @Override public void draw(Canvas canvas) {
        if (!hasGeometry || !isVisible()) return;
        if (paintAlpha == 0 && colorFilter == null) return;
        canvas.drawPath(path, paint);
    }
    @Override public void setAlpha(int value) {
        if (value < 0 || value > 255) throw new IllegalArgumentException("alpha must be in [0,255]");
        if (alpha != value) { alpha = value; updatePaint(); invalidateSelf(); }
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter filter) {
        if (colorFilter != filter) {
            colorFilter = filter;
            paint.setColorFilter(filter);
            invalidateSelf();
        }
    }
    @Override public ColorFilter getColorFilter() { return colorFilter; }
    @Override public void setTint(int color) { throw new UnsupportedOperationException("polygon tint is not supported"); }
    @Override public void setTintList(ColorStateList tint) {
        if (tint != null) throw new UnsupportedOperationException("polygon tint is not supported");
    }
    @Override public void setTintMode(PorterDuff.Mode mode) {
        if (mode != null) throw new UnsupportedOperationException("polygon tint is not supported");
    }
    private void updatePaint() {
        paint.setColor(color);
        paintAlpha = (Color.alpha(color) * alpha + 127) / 255;
        paint.setAlpha(paintAlpha);
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void getOutline(Outline outline) { outline.setEmpty(); outline.setAlpha(0); }
}
