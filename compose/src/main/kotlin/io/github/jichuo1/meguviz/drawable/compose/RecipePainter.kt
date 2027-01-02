// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.compose

import android.graphics.drawable.Drawable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.LayoutDirection
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.Length
import kotlin.math.roundToInt

/**
 * Draws a [DrawingRecipe] with the shared Canvas backend ([RecipeDrawable]); Compose adds no second
 * renderer. One painter owns one drawable, so it must not be shared between unrelated owners.
 *
 * What invalidates what:
 * - **recipe, density**: the drawable fixes both for its lifetime, so a change needs a new painter;
 *   [rememberRecipePainter] keys on them and releases the old one.
 * - **state**: [state] updates the drawable and redraws only if its appearance changed.
 * - **size**: applied as drawable bounds at draw time; the drawable recomputes geometry only when
 *   the rounded pixel size changes.
 * - **layout direction**: with [mirrorInRtl], right-to-left draws the recipe flipped horizontally
 *   (corner radii and gradient direction included). The recipe itself is direction-agnostic, so
 *   nothing is cached per direction.
 *
 * Sizes are rounded to whole pixels because the backend works on integer bounds; degenerate frames
 * (zero/non-finite size, stroke wider than or equal to bounds, non-finite DP radii, or collapsed
 * linear-gradient endpoints at integer bounds) safely skip drawing instead of throwing during a
 * Compose frame. Call [close] when constructing a painter outside [rememberRecipePainter];
 * composition releases remembered painters automatically.
 */
public class RecipePainter(
    public val recipe: DrawingRecipe,
    density: Float,
    public val mirrorInRtl: Boolean = false,
    state: DrawableState = DrawableState.Default,
) : Painter(), RememberObserver, AutoCloseable {
    private val drawable = RecipeDrawable(recipe, density)
    private val stateful = drawable.isStateful
    private val strokeLength: Length? = recipe.stroke()?.width()
    private val fixedStrokePx: Float = if (strokeLength == null) {
        0f
    } else if (strokeLength.unit() == Length.Unit.PX) {
        strokeLength.value()
    } else if (strokeLength.unit() == Length.Unit.DP) {
        strokeLength.value() * density
    } else {
        0f
    }
    private val radiiFinite: Boolean = checkRadiiFinite(recipe, density)
    private var redrawTick by mutableIntStateOf(0)
    private var drawing = false
    private var closed = false

    /** True once released, either by composition forgetting the painter or by [close]. */
    public val isClosed: Boolean get() = closed

    private val callback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) {
            // Bounds changes made while drawing invalidate the drawable; that must not schedule another draw.
            if (!drawing && !closed) redrawTick++
        }

        override fun scheduleDrawable(who: Drawable, what: Runnable, whenMillis: Long) = Unit

        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }

    init {
        if (stateful) drawable.setState(state.sharedStateSet())
        drawable.callback = callback
    }

    /**
     * The state last applied; assigning an equal value is free. A closed painter ignores
     * assignments: a side effect from the composition that replaced it may still run.
     */
    public var state: DrawableState = state
        set(value) {
            if (closed) return
            if (field != value) {
                field = value
                if (stateful) {
                    val changed = drawingDuring { drawable.setState(value.sharedStateSet()) }
                    if (changed) redrawTick++
                }
            }
        }

    override val intrinsicSize: Size
        get() {
            val metrics = recipe.metrics()
            val width = metrics.intrinsicWidth()
            val height = metrics.intrinsicHeight()
            return if (width < 0 || height < 0) Size.Unspecified else Size(width.toFloat(), height.toFloat())
        }

    // Painter calls these from inside draw(); the draw in progress already uses the new values, so
    // the drawable's own invalidation must not schedule yet another one.
    override fun applyAlpha(alpha: Float): Boolean {
        if (closed) return true
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else if (alpha.isNaN() || alpha < 0f) 0f else 1f
        val next = (clamped * 255f).roundToInt()
        drawingDuring { drawable.alpha = next }
        return true
    }

    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        if (closed) return true
        val next = colorFilter?.asAndroidColorFilter()
        drawingDuring { drawable.colorFilter = next }
        return true
    }

    private inline fun <T> drawingDuring(action: () -> T): T {
        val outer = drawing
        drawing = true
        return try {
            action()
        } finally {
            drawing = outer
        }
    }

    private fun strokeFits(width: Int, height: Int): Boolean {
        val length = strokeLength ?: return true
        val strokeWidth = if (length.unit() == Length.Unit.BOUNDS_FRACTION) {
            length.value() * (if (length.axis() == Length.Axis.WIDTH) width else height).toFloat()
        } else {
            fixedStrokePx
        }
        if (!strokeWidth.isFinite() || strokeWidth >= width || strokeWidth >= height) return false
        val inset = strokeWidth * 0.5f
        return (width.toFloat() - inset) > inset && (height.toFloat() - inset) > inset
    }

    private fun gradientFits(width: Int, height: Int): Boolean {
        val fill = recipe.fill()
        if (fill.kind() != io.github.jichuo1.meguviz.drawable.model.FillSpec.Kind.LINEAR_GRADIENT) return true
        val w = width.toDouble()
        val h = height.toDouble()
        val startX = (fill.startX().toDouble() * w).toFloat()
        val startY = (fill.startY().toDouble() * h).toFloat()
        val endX = (fill.endX().toDouble() * w).toFloat()
        val endY = (fill.endY().toDouble() * h).toFloat()
        return startX.isFinite() && startY.isFinite() && endX.isFinite() && endY.isFinite()
            && !(startX == endX && startY == endY)
    }

    override fun DrawScope.onDraw() {
        // Reading the tick subscribes this draw to external invalidation.
        @Suppress("UNUSED_VARIABLE") val subscription = redrawTick
        if (closed || !radiiFinite || !size.width.isFinite() || !size.height.isFinite()) return
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width <= 0 || height <= 0 || !strokeFits(width, height) || !gradientFits(width, height)) return
        val mirror = mirrorInRtl && layoutDirection == LayoutDirection.Rtl
        drawingDuring {
            drawable.setBounds(0, 0, width, height)
            drawIntoCanvas { canvas ->
                val target = canvas.nativeCanvas
                if (mirror) {
                    val saved = target.save()
                    try {
                        target.scale(-1f, 1f, width / 2f, height / 2f)
                        drawable.draw(target)
                    } finally {
                        target.restoreToCount(saved)
                    }
                } else {
                    drawable.draw(target)
                }
            }
        }
    }

    /** Detaches the drawable from this painter. Idempotent; drawing afterwards is a no-op. */
    override fun close() {
        if (closed) return
        closed = true
        drawable.callback = null
        drawable.setVisible(false, false)
    }

    override fun onRemembered(): Unit = Unit

    override fun onForgotten(): Unit = close()

    override fun onAbandoned(): Unit = close()
}

private fun checkRadiiFinite(recipe: DrawingRecipe, density: Float): Boolean {
    val shape = recipe.shape()
    if (shape.kind() != io.github.jichuo1.meguviz.drawable.model.ShapeSpec.Kind.ROUND_RECT) return true
    // RecipeDrawable already verified density is finite and > 0, and Length.dp rejects non-finite or
    // negative values, so value * density cannot overflow when density <= 1f.
    if (density <= 1f) return true
    // Stay on ShapeSpec.radii() from core 1.0.0 (uniformRadius/radiusAt were added after 1.0.0) so
    // -Pmeguviz.againstPublished=true remains compatible with meguviz-drawable-android:1.0.0.
    val radii = shape.radii()
    var previous: Length? = null
    for (i in radii.indices) {
        val len = radii[i]
        if (len === previous) continue
        previous = len
        if (len.unit() == Length.Unit.DP && !(len.value() * density).isFinite()) return false
    }
    return true
}
