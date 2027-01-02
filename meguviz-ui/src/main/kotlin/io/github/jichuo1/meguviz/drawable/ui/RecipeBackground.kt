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
import io.github.jichuo1.meguviz.drawable.android.ViewSlots
import io.github.jichuo1.meguviz.drawable.binding.BindingScope
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.ui.EffectMask
import io.github.jichuo1.meguviz.ui.PropertyBinding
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
 *   `densityDpi` or float `density` differs from the last successful write, an equal recipe is no
 *   longer skipped, so the next submit rebuilds the drawable for the new density;
 * - if business code replaces the background, the next write neither overwrites it nor pretends it
 *   still owns it: [isOwned] turns false until [reclaim] is called;
 * - releasing the View, rebinding it, or closing the session closes this object, which clears the
 *   background only if it is still the one installed here and flips [isOwned] to false even if no
 *   write had occurred yet.
 *
 * Registers [BACKGROUND_PROPERTY] (`"background"`) exclusively on the [UiSession] node, so conflicts
 * with another background owner (such as `LumenUiBridge`) fail fast; coexists cleanly with
 * [bindRecipeForeground] (`"foreground"`) on the same View. Never store a [RecipeBackground] as a
 * value in a `WeakHashMap<View, ...>`. Owner (main) thread only, like the rest of MeguvizUI.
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

    /**
     * The state shared with the property's write function. Preserves the 1.0.0 binary shell while
     * delegating state tracking to [RecipeSlotWriter].
     */
    internal class Writer(slot: SlotBinding<Drawable>, view: View) {
        internal val delegate: RecipeSlotWriter = RecipeSlotWriter(
            slot = slot,
            view = view,
            slotTarget = null,
            supported = true,
        )

        var written: Boolean
            get() = delegate.written
            set(value) {
                delegate.written = value
            }

        var lost: Boolean
            get() = delegate.lost
            set(value) {
                delegate.lost = value
            }

        var reclaim: Boolean
            get() = delegate.reclaim
            set(value) {
                delegate.reclaim = value
            }

        fun write(recipe: DrawingRecipe) {
            delegate.write(recipe)
        }

        fun owned(): Boolean = delegate.owned()
    }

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
     * False once closed or once business code replaced the background after this object installed
     * one. Further writes after a host replacement leave the host's drawable alone.
     */
    public val isOwned: Boolean get() = writer.owned()

    /**
     * Takes the property back: the next write installs the submitted recipe over whatever is there,
     * including the recipe that was last submitted while the host owned the background.
     */
    public fun reclaim() {
        check(!writer.delegate.closed) { "Cannot reclaim RecipeBackground after it has been closed" }
        check(writer.written || writer.lost) {
            "Cannot reclaim RecipeBackground before any DrawingRecipe has been installed"
        }
        // Invalidate first so a closed binding throws before mutating writer.reclaim; also ensures
        // resubmitting the last recipe submitted while the host owned the background is not skipped.
        binding.invalidate()
        writer.reclaim = true
    }

    override fun close() {
        closeRecipeBinding(writer.delegate, binding, scope, releaseSlot)
    }
}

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
    val writer = RecipeBackground.Writer(slot, view)
    return bindRecipeSlot(
        ref = ref,
        propertyId = propertyId,
        effect = EffectMask.PAINT or EffectMask.LAYOUT,
        slot = slot,
        writer = writer.delegate,
    ) { bound, releaseSlot ->
        RecipeBackground(bound, releaseSlot, writer)
    }
}
