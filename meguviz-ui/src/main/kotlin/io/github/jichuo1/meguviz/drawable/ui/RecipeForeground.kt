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
import io.github.jichuo1.meguviz.drawable.android.ViewSlots
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.ui.EffectMask
import io.github.jichuo1.meguviz.ui.PropertyBinding
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.ViewRef
import io.github.jichuo1.meguviz.ui.scheduler.SubmitResult

/** The property id [bindRecipeForeground] registers by default. */
public const val FOREGROUND_PROPERTY: String = "foreground"

/**
 * A [DrawingRecipe] kept on a View foreground through MeguvizUI's property system.
 *
 * Delegates to [ViewSlots.foreground] with the exact same ownership, composite
 * `(densityDpi, density)` tracking, skip-equal, host-replacement detection, and cleanup semantics
 * as [RecipeBackground] (without touching View padding). Registers [FOREGROUND_PROPERTY]
 * (`"foreground"`) exclusively so it coexists cleanly with [bindRecipeBackground] or
 * `LumenUiBridge` on the same View.
 *
 * Because this module requires `minSdk = 27` (where [View.setForeground] is always available),
 * [isSupported] is always `true` on supported Android runtimes; the property is retained for
 * source/binary compatibility with callers that check it.
 *
 * Never store a [RecipeForeground] as a value in a `WeakHashMap<View, ...>`. Owner (main) thread
 * only, like the rest of MeguvizUI.
 */
public class RecipeForeground internal constructor(
    private val binding: PropertyBinding<*, DrawingRecipe>,
    private val releaseSlot: () -> Unit,
    private val writer: RecipeSlotWriter,
    public val isSupported: Boolean,
) : AutoCloseable {
    /**
     * Hands the recipe to MeguvizUI's scheduler; the write happens in a frame if the binding is
     * still valid. Fails fast with [IllegalArgumentException] if [recipe] declares non-zero optical
     * insets, which `RecipeDrawable` does not support.
     */
    public fun submit(recipe: DrawingRecipe): SubmitResult {
        requireSupportedRecipe(recipe)
        return binding.submit(recipe)
    }

    /** Forgets the last applied recipe so that the next [submit] writes even if equal. */
    public fun invalidate(): Unit = binding.invalidate()

    /** Writes that reached the View, and submissions skipped as equal. */
    public val writes: Long get() = binding.writes
    public val skips: Long get() = binding.skips

    /**
     * False once closed, when [isSupported] is false, or once business code replaced the foreground
     * after this object installed one. Further writes after a host replacement leave the host's
     * drawable alone.
     */
    public val isOwned: Boolean get() = writer.owned()

    /**
     * Takes the property back: the next write installs the submitted recipe over whatever is there.
     * No-op when [isSupported] is false.
     */
    public fun reclaim() {
        if (!isSupported) return
        check(!writer.closed) { "Cannot reclaim RecipeForeground after it has been closed" }
        check(writer.written || writer.lost) {
            "Cannot reclaim RecipeForeground before any DrawingRecipe has been installed"
        }
        binding.invalidate()
        writer.reclaim = true
    }

    override fun close() {
        closeRecipeBinding(writer, binding, scope = null, releaseSlot = releaseSlot)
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
    val target = requireNotNull(view) { "view must not be null when creating a foreground slot" }
    return ViewSlots.foreground(target)
}

/**
 * Binds a [RecipeForeground] to the View behind [ref].
 *
 * Registers [propertyId] (defaults to [FOREGROUND_PROPERTY]) with the session, so it coexists
 * cleanly with [bindRecipeBackground] on the same View while refusing conflicting owners of the
 * same foreground property. Delegates to [ViewSlots.foreground]; on this module's supported Android
 * runtimes (`minSdk = 27`), [RecipeForeground.isSupported] is always `true`.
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
    val writer = RecipeSlotWriter(slot, view, slotTarget, supported)
    return bindRecipeSlot(
        ref = ref,
        propertyId = propertyId,
        effect = EffectMask.PAINT,
        slot = slot,
        writer = writer,
    ) { bound, releaseSlot ->
        RecipeForeground(bound, releaseSlot, writer, supported)
    }
}
