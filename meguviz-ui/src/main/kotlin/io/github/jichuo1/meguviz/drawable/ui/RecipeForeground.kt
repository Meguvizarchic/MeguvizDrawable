// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.ui

import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.android.ViewSlots
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.ui.EffectMask
import io.github.jichuo1.meguviz.ui.PropertyBinding
import io.github.jichuo1.meguviz.ui.PropertyOwnership
import io.github.jichuo1.meguviz.ui.PropertySpec
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.ViewRef
import io.github.jichuo1.meguviz.ui.scheduler.SubmitResult

/** The property id [bindRecipeForeground] registers by default. */
public const val FOREGROUND_PROPERTY: String = "foreground"

/**
 * A [DrawingRecipe] kept on a View foreground through MeguvizUI's property system.
 *
 * On API 23+ this delegates to [ViewSlots.foreground] with the exact same ownership, composite
 * `(densityDpi, density)` tracking, skip-equal, host-replacement detection, and cleanup semantics
 * as [RecipeBackground] (without touching View padding). Registers [FOREGROUND_PROPERTY]
 * (`"foreground"`) exclusively so it coexists cleanly with [bindRecipeBackground] or
 * `LumenUiBridge` on the same View. On platforms below API 23 (where [View.setForeground] does not
 * exist), [bindRecipeForeground] safely degrades to a no-op binding: [isSupported] and [isOwned]
 * are false, and [submit]/[reclaim]/[close] succeed without throwing.
 *
 * Never store a [RecipeForeground] as a value in a `WeakHashMap<View, ...>`. Owner (main) thread
 * only, like the rest of MeguvizUI.
 */
public class RecipeForeground internal constructor(
    private val binding: PropertyBinding<*, DrawingRecipe>,
    private val releaseSlot: () -> Unit,
    private val writer: Writer,
    public val isSupported: Boolean,
) : AutoCloseable {
    internal class Writer(
        private val slotTarget: SlotBinding.Slot<Drawable>,
        private val slot: SlotBinding<Drawable>,
        private val view: View,
        private val supported: Boolean,
    ) {
        var written: Boolean = false
        var lost: Boolean = false
        var reclaim: Boolean = false
        private var writtenDensityKey: Long = 0L
        private var pendingRecipe: DrawingRecipe? = null
        private var pendingDensity: Float = 1f
        private val drawableFactory = SlotBinding.Factory<Drawable> {
            RecipeDrawable(pendingRecipe!!, pendingDensity)
        }

        fun densityUnchanged(): Boolean {
            if (!supported) return true
            val metrics = view.resources.displayMetrics
            return written && writtenDensityKey == packRecipeDensityKey(metrics.densityDpi, metrics.density)
        }

        fun write(recipe: DrawingRecipe) {
            if (!supported) return
            val metrics = view.resources.displayMetrics
            val density = metrics.density
            val revision = packRecipeDensityKey(metrics.densityDpi, density)
            if (reclaim) {
                val created = RecipeDrawable(recipe, density)
                val tookOver = slot.takeOver(created, recipe, revision)
                reclaim = false
                lost = !tookOver
                if (tookOver) {
                    written = true
                    writtenDensityKey = revision
                }
            } else if (!written) {
                val result = ensureWithReusableFactory(slotTarget.get(), recipe, revision, density)
                if (result == SlotBinding.Ensure.NOT_OWNED) {
                    lost = true
                } else {
                    written = true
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

        fun owned(): Boolean = supported && !lost && (!written || slot.isOwned)
    }

    /** Hands the recipe to MeguvizUI's scheduler; the write happens in a frame if the binding is still valid. */
    public fun submit(recipe: DrawingRecipe): SubmitResult = binding.submit(recipe)

    /** Forgets the last applied recipe so that the next [submit] writes even if equal. */
    public fun invalidate(): Unit = binding.invalidate()

    /** Writes that reached the View, and submissions skipped as equal. */
    public val writes: Long get() = binding.writes
    public val skips: Long get() = binding.skips

    /**
     * False on platforms below API 23 or once business code replaced the foreground after this
     * object installed one. Further writes then leave the host's drawable alone.
     */
    public val isOwned: Boolean get() = writer.owned()

    /**
     * Takes the property back: the next write installs the submitted recipe over whatever is there.
     * No-op when [isSupported] is false.
     */
    public fun reclaim() {
        if (!isSupported) return
        check(writer.written || writer.lost) { "nothing was installed yet" }
        binding.invalidate()
        writer.reclaim = true
    }

    override fun close() {
        var failure: Throwable? = null
        try {
            binding.close()
        } catch (error: Throwable) {
            failure = error
        }
        try {
            releaseSlot.invoke()
        } catch (cleanup: Throwable) {
            failure = combineRecipeFailure(failure, cleanup)
        }
        if (failure != null) throw failure
    }
}

internal typealias ForegroundSlotRelease = SlotRelease

internal object NoOpForegroundSlot : SlotBinding.Slot<Drawable> {
    override fun get(): Drawable? = null
    override fun set(value: Drawable?) = Unit
}

internal fun packForegroundDensityKey(densityDpi: Int, density: Float): Long =
    packRecipeDensityKey(densityDpi, density)

internal fun createForegroundSlot(view: View?, sdkInt: Int): SlotBinding.Slot<Drawable>? {
    if (sdkInt < 23) return null
    val target = requireNotNull(view) { "view is required" }
    return ViewSlots.foreground(target)
}

/**
 * Binds a [RecipeForeground] to the View behind [ref].
 *
 * Registers [propertyId] (defaults to [FOREGROUND_PROPERTY]) with the session, so it coexists
 * cleanly with [bindRecipeBackground] on the same View while refusing conflicting owners of the
 * same foreground property. On API 23+ this delegates to [ViewSlots.foreground]; below API 23 it
 * safely degrades to a no-op binding ([RecipeForeground.isSupported] == false).
 */
public fun <V : View> UiSession.bindRecipeForeground(
    ref: ViewRef<V>,
    propertyId: String = FOREGROUND_PROPERTY,
): RecipeForeground {
    assertOwner()
    val view = ref.get()
    val platformSlot = createForegroundSlot(view, Build.VERSION.SDK_INT)
    val supported = platformSlot != null
    val slotTarget = platformSlot ?: NoOpForegroundSlot
    val slot = SlotBinding(slotTarget)
    val releaseSlot = SlotRelease(slot)
    var binding: PropertyBinding<V, DrawingRecipe>? = null
    try {
        val writer = RecipeForeground.Writer(slotTarget, slot, view, supported)
        val spec = PropertySpec<V, DrawingRecipe>(
            id = propertyId,
            effect = EffectMask.PAINT,
            ownership = PropertyOwnership.EXCLUSIVE,
            coalescible = true,
            equivalent = RECIPE_EQUIVALENT,
            comparisonAllowed = { writer.densityUnchanged() },
            resourceSensitive = true,
            write = { _, recipe -> writer.write(recipe) },
        )
        val bound = bind(ref, spec)
        binding = bound
        onRelease(ref, releaseSlot)
        return RecipeForeground(bound, releaseSlot, writer, supported)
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
