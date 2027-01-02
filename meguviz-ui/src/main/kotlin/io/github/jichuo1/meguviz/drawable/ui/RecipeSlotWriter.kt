// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.ui

import android.graphics.drawable.Drawable
import android.view.View
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.binding.BindingScope
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.ui.EffectMask
import io.github.jichuo1.meguviz.ui.PropertyBinding
import io.github.jichuo1.meguviz.ui.PropertyOwnership
import io.github.jichuo1.meguviz.ui.PropertySpec
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.ViewRef

/**
 * Shared ownership, composite `(densityDpi, density)` caching, and close state machine backing
 * both [RecipeBackground] and [RecipeForeground].
 *
 * Uses only the 1.0.0 [SlotBinding] and [DrawingRecipe] ABI so `-Pmeguviz.againstPublished=true`
 * remains green against `meguviz-drawable-android:1.0.0`.
 */
internal class RecipeSlotWriter(
    private val slot: SlotBinding<Drawable>,
    private val view: View,
    private val slotTarget: SlotBinding.Slot<Drawable>?,
    private val supported: Boolean,
) {
    private var _written: Boolean = false
    var written: Boolean
        get() = _written
        set(value) {
            _written = value
            if (!value) hasSampledDensity = false
        }

    var lost: Boolean = false
    var reclaim: Boolean = false
    var closed: Boolean = false
        private set

    /** Packed `(densityDpi, floatToRawIntBits(density))` of the last successful write. */
    private var writtenDensityKey: Long = 0L

    /**
     * Single-frame sample captured during [densityUnchanged] and consumed immediately by [write]
     * when `PropertyBinding.apply` decides not to skip, eliminating a second `displayMetrics` read
     * in the same frame.
     */
    private var sampledDensityKey: Long = 0L
    private var sampledDensity: Float = 1f
    private var hasSampledDensity: Boolean = false

    private var pendingRecipe: DrawingRecipe? = null
    private var pendingDensity: Float = 1f
    private val drawableFactory = SlotBinding.Factory<Drawable> {
        val recipe = checkNotNull(pendingRecipe) {
            "No pending DrawingRecipe available when creating RecipeDrawable"
        }
        RecipeDrawable(recipe, pendingDensity)
    }

    /**
     * Whether the property binding may skip an equal recipe. It must not once either `densityDpi`
     * or float `density` differs from the last successful write: the skip happens before [write],
     * so the revision check there would never run.
     */
    fun densityUnchanged(): Boolean {
        if (!supported) return true
        if (closed || !_written) {
            hasSampledDensity = false
            return false
        }
        val metrics = view.resources.displayMetrics
        val density = metrics.density
        val key = packRecipeDensityKey(metrics.densityDpi, density)
        sampledDensityKey = key
        sampledDensity = density
        hasSampledDensity = true
        return writtenDensityKey == key
    }

    fun write(recipe: DrawingRecipe) {
        if (!supported || closed) return
        val density: Float
        val revision: Long
        if (hasSampledDensity) {
            hasSampledDensity = false
            density = sampledDensity
            revision = sampledDensityKey
        } else {
            val metrics = view.resources.displayMetrics
            density = metrics.density
            // A density or densityDpi change produces a new revision, rebuilding the drawable.
            revision = packRecipeDensityKey(metrics.densityDpi, density)
        }
        if (reclaim) {
            val created = RecipeDrawable(recipe, density)
            val tookOver = slot.takeOver(created, recipe, revision)
            reclaim = false
            lost = !tookOver
            if (tookOver) {
                _written = true
                writtenDensityKey = revision
            }
        } else if (!_written) {
            val expected = if (slotTarget != null) slotTarget.get() else view.background
            val result = ensureWithReusableFactory(expected, recipe, revision, density)
            if (result == SlotBinding.Ensure.NOT_OWNED) {
                lost = true
            } else {
                _written = true
                writtenDensityKey = revision
            }
        } else {
            val result = ensureWithReusableFactory(null, recipe, revision, density)
            if (result == SlotBinding.Ensure.NOT_OWNED) {
                lost = true
            } else {
                writtenDensityKey = revision
            }
        }
    }

    private fun ensureWithReusableFactory(
        expected: Drawable?,
        recipe: DrawingRecipe,
        revision: Long,
        density: Float,
    ): SlotBinding.Ensure {
        pendingRecipe = recipe
        pendingDensity = density
        return try {
            slot.ensure(expected, recipe, revision, drawableFactory)
        } finally {
            pendingRecipe = null
        }
    }

    fun markClosed() {
        closed = true
        hasSampledDensity = false
    }

    fun owned(): Boolean = supported && !closed && !lost && (!_written || slot.isOwned)
}

internal class SlotRelease(
    private var slot: SlotBinding<Drawable>?,
    private var writer: RecipeSlotWriter?,
) : () -> Unit {
    internal constructor(slot: SlotBinding<Drawable>?) : this(slot, null)

    override fun invoke() {
        val current = slot
        val target = writer
        slot = null
        writer = null
        target?.markClosed()
        current?.close()
    }
}

internal val RECIPE_EQUIVALENT: (DrawingRecipe, DrawingRecipe) -> Boolean = { previous, next -> previous == next }

internal fun packRecipeDensityKey(densityDpi: Int, density: Float): Long =
    (densityDpi.toLong() shl 32) or (java.lang.Float.floatToRawIntBits(density).toLong() and 0xFFFFFFFFL)

/**
 * Validates that [recipe] satisfies the Android [RecipeDrawable] backend invariants synchronously at
 * `submit()` time so an unsupported recipe never throws inside `UiScheduler`'s frame callback.
 */
internal fun requireSupportedRecipe(recipe: DrawingRecipe) {
    val metrics = recipe.metrics()
    require(
        metrics.opticalInsetLeft() == 0 &&
            metrics.opticalInsetTop() == 0 &&
            metrics.opticalInsetRight() == 0 &&
            metrics.opticalInsetBottom() == 0,
    ) {
        "DrawingRecipe optical insets are not supported by RecipeDrawable " +
            "(left=${metrics.opticalInsetLeft()}, top=${metrics.opticalInsetTop()}, " +
            "right=${metrics.opticalInsetRight()}, bottom=${metrics.opticalInsetBottom()})"
    }
}

private fun isFatalRecipeError(error: Throwable): Boolean =
    error is VirtualMachineError || error is ThreadDeath || error is LinkageError

internal fun combineRecipeFailure(first: Throwable?, next: Throwable): Throwable {
    if (first == null) return next
    if (first === next) return first
    if ((next is Error && first !is Error) || (isFatalRecipeError(next) && !isFatalRecipeError(first))) {
        next.addSuppressed(first)
        return next
    }
    first.addSuppressed(next)
    return first
}

internal inline fun <V : View, R> UiSession.bindRecipeSlot(
    ref: ViewRef<V>,
    propertyId: String,
    effect: EffectMask,
    slot: SlotBinding<Drawable>,
    writer: RecipeSlotWriter,
    createHandle: (PropertyBinding<V, DrawingRecipe>, SlotRelease) -> R,
): R {
    val releaseSlot = SlotRelease(slot, writer)
    var binding: PropertyBinding<V, DrawingRecipe>? = null
    try {
        val spec = PropertySpec<V, DrawingRecipe>(
            id = propertyId,
            effect = effect,
            ownership = PropertyOwnership.EXCLUSIVE,
            coalescible = true,
            equivalent = RECIPE_EQUIVALENT,
            comparisonAllowed = { writer.densityUnchanged() },
            resourceSensitive = true,
            write = { _, recipe -> writer.write(recipe) },
        )
        val bound = bind(ref, spec)
        binding = bound
        // UiSession.bind already closes `binding` on node release/rebind; register only the detachable
        // slot release so early close() nulls both `slot` and `writer`, retaining no View or Writer.
        onRelease(ref, releaseSlot)
        return createHandle(bound, releaseSlot)
    } catch (failure: Throwable) {
        var primary = failure
        try {
            binding?.close()
        } catch (cleanup: Throwable) {
            primary = combineRecipeFailure(primary, cleanup)
        }
        try {
            releaseSlot.invoke()
        } catch (cleanup: Throwable) {
            primary = combineRecipeFailure(primary, cleanup)
        }
        throw primary
    }
}

internal fun closeRecipeBinding(
    writer: RecipeSlotWriter,
    binding: PropertyBinding<*, DrawingRecipe>,
    scope: BindingScope?,
    releaseSlot: (() -> Unit)?,
) {
    var failure: Throwable? = null
    try {
        binding.close()
    } catch (error: Throwable) {
        failure = error
    }
    writer.markClosed()
    try {
        if (scope != null) scope.close() else releaseSlot?.invoke()
    } catch (cleanup: Throwable) {
        failure = combineRecipeFailure(failure, cleanup)
    }
    if (failure != null) throw failure
}
