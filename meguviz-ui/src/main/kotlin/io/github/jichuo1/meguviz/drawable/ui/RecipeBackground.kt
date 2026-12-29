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
import io.github.jichuo1.meguviz.drawable.android.ViewSlots
import io.github.jichuo1.meguviz.drawable.binding.BindingScope
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.ui.EffectMask
import io.github.jichuo1.meguviz.ui.PropertyBinding
import io.github.jichuo1.meguviz.ui.PropertyOwnership
import io.github.jichuo1.meguviz.ui.PropertySpec
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.ViewRef
import io.github.jichuo1.meguviz.ui.scheduler.SubmitResult

/** The property id [bindRecipeBackground] registers by default; the Lumen bridge reserves the same one. */
public const val BACKGROUND_PROPERTY: String = "background"

/**
 * A [DrawingRecipe] kept on a View background through MeguvizUI's property system.
 *
 * MeguvizUI decides *when* a write happens (frame scheduling, coalescing, and the attach, rebind,
 * theme and resource epochs that make a pending write stale). This class decides *what* a write
 * does, using the drawable ownership rules:
 * - an equal recipe is skipped by the property binding, and a repeated write of the same recipe at
 *   the same density keeps the installed drawable instead of building another; once the View's
 *   density differs from the last write, an equal recipe is no longer skipped, so the next submit
 *   rebuilds the drawable for the new density;
 * - if business code replaces the background, the next write neither overwrites it nor pretends it
 *   still owns it: [isOwned] turns false until [reclaim] is called;
 * - releasing the View, rebinding it, or closing the session closes this object, which clears the
 *   background only if it is still the one installed here.
 *
 * Binding is the act of claiming the property: the first write replaces whatever background the View
 * has, the way a MeguvizUI property write always does. Owner (main) thread only, like the rest of
 * MeguvizUI.
 */
public class RecipeBackground private constructor(
    private val binding: PropertyBinding<*, DrawingRecipe>,
    private val scope: BindingScope?,
    private val releaseSlot: (() -> Unit)?,
    private val writer: Writer,
) : AutoCloseable {
    /** Preserves the 1.0.0 binary constructor signature. */
    internal constructor(
        binding: PropertyBinding<*, DrawingRecipe>,
        scope: BindingScope,
        writer: Writer,
    ) : this(binding, scope, null, writer)

    internal constructor(
        binding: PropertyBinding<*, DrawingRecipe>,
        releaseSlot: () -> Unit,
        writer: Writer,
    ) : this(binding, null, releaseSlot, writer)

    /** The state shared with the property's write function. */
    internal class Writer(private val slot: SlotBinding<Drawable>, private val view: View) {
        var written: Boolean = false
        var lost: Boolean = false
        var reclaim: Boolean = false
        /** Packed (densityDpi, floatToRawIntBits(density)) of the last write; 0L before the first one. */
        private var writtenDensityKey: Long = 0L
        private var pendingRecipe: DrawingRecipe? = null
        private var pendingDensity: Float = 1f
        private val drawableFactory = SlotBinding.Factory<Drawable> {
            RecipeDrawable(pendingRecipe!!, pendingDensity)
        }

        private fun currentDensityKey(): Long {
            val metrics = view.resources.displayMetrics
            return packDensity(metrics.densityDpi, metrics.density)
        }

        /**
         * Whether the property binding may skip an equal recipe. It must not once either the
         * densityDpi or the float display density has changed: the skip happens before [write], so
         * the revision check there would never run.
         */
        fun densityUnchanged(): Boolean =
            writtenDensityKey != 0L && writtenDensityKey == currentDensityKey()

        fun write(recipe: DrawingRecipe) {
            val metrics = view.resources.displayMetrics
            val density = metrics.density
            // A density or densityDpi change produces a new revision, rebuilding the drawable.
            val revision = packDensity(metrics.densityDpi, density)
            writtenDensityKey = revision
            if (reclaim) {
                reclaim = false
                val tookOver = slot.takeOver(RecipeDrawable(recipe, density), recipe, revision)
                lost = !tookOver
                if (tookOver) written = true
            } else if (!written) {
                val result = ensureWithReusableFactory(view.background, recipe, revision, density)
                if (result == SlotBinding.Ensure.NOT_OWNED) lost = true else written = true
            } else if (ensureWithReusableFactory(null, recipe, revision, density) == SlotBinding.Ensure.NOT_OWNED) {
                lost = true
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

        fun owned(): Boolean = !lost && (!written || slot.isOwned)

        private companion object {
            fun packDensity(densityDpi: Int, density: Float): Long =
                (densityDpi.toLong() shl 32) or (java.lang.Float.floatToRawIntBits(density).toLong() and 0xFFFFFFFFL)
        }
    }

    /** Hands the recipe to MeguvizUI's scheduler; the write happens in a frame if the binding is still valid. */
    public fun submit(recipe: DrawingRecipe): SubmitResult = binding.submit(recipe)

    /** Forgets the last applied recipe so that the next [submit] writes even if equal. */
    public fun invalidate(): Unit = binding.invalidate()

    /** Writes that reached the View, and submissions skipped as equal. */
    public val writes: Long get() = binding.writes
    public val skips: Long get() = binding.skips

    /**
     * False once business code replaced the background after this object installed one. Further
     * writes then leave the host's drawable alone.
     */
    public val isOwned: Boolean get() = writer.owned()

    /**
     * Takes the property back: the next write installs the submitted recipe over whatever is there,
     * including the recipe that was last submitted while the host owned the background.
     */
    public fun reclaim() {
        check(writer.written || writer.lost) { "nothing was installed yet" }
        writer.reclaim = true
        // Writes made while the host owned the background still updated the binding's cache;
        // without this, resubmitting that same recipe would be skipped and never take the slot back.
        binding.invalidate()
    }

    override fun close() {
        try {
            binding.close()
        } finally {
            if (scope != null) scope.close() else releaseSlot?.invoke()
        }
    }
}

private class SlotRelease(private var slot: SlotBinding<Drawable>?) : () -> Unit {
    override fun invoke() {
        val current = slot ?: return
        slot = null
        current.close()
    }
}

private val RECIPE_EQUIVALENT: (DrawingRecipe, DrawingRecipe) -> Boolean = { previous, next -> previous == next }

/**
 * Binds a [RecipeBackground] to the View behind [ref].
 *
 * Registers [propertyId] with the session, so a second owner of the same property (another binding,
 * the Lumen bridge's reservation) is refused with MeguvizUI's own conflict error before anything is
 * written. The binding closes with the View's release, a rebind of the node, or the session.
 */
public fun <V : View> UiSession.bindRecipeBackground(
    ref: ViewRef<V>,
    padding: ViewSlots.PaddingPolicy = ViewSlots.PaddingPolicy.PRESERVE_HOST,
    propertyId: String = BACKGROUND_PROPERTY,
): RecipeBackground {
    assertOwner()
    val view = ref.get()
    val slot = SlotBinding(ViewSlots.background(view, padding))
    val releaseSlot = SlotRelease(slot)
    var binding: PropertyBinding<V, DrawingRecipe>? = null
    try {
        val writer = RecipeBackground.Writer(slot, view)
        val spec = PropertySpec<V, DrawingRecipe>(
            id = propertyId,
            effect = EffectMask.PAINT or EffectMask.LAYOUT,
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
        // slot release so early RecipeBackground.close() leaves no strong reference to Writer or View.
        onRelease(ref, releaseSlot)
        return RecipeBackground(bound, releaseSlot, writer)
    } catch (failure: Throwable) {
        try {
            binding?.close()
        } catch (cleanup: Throwable) {
            if (cleanup !== failure) failure.addSuppressed(cleanup)
        } finally {
            try {
                releaseSlot.invoke()
            } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}
