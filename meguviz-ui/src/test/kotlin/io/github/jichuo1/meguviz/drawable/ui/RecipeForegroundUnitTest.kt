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
import io.github.jichuo1.meguviz.drawable.binding.BindingScope
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.LayoutMetrics
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import io.github.jichuo1.meguviz.ui.PropertyBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Pure JVM unit tests for [RecipeBackground], [RecipeForeground], density packing, optical-inset validation, and close lifecycle. */
public class RecipeForegroundUnitTest {
    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateUninit(type: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe")
        theUnsafe.isAccessible = true
        val unsafe = theUnsafe.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, type) as T
    }

    private fun recipeWithOpticalInsets(left: Int, top: Int, right: Int, bottom: Int): DrawingRecipe =
        DrawingRecipe(
            ShapeSpec.rectangle(),
            FillSpec.solid(0xFF336699.toInt()),
            null,
            LayoutMetrics(-1, -1, 0, 0, 0, 0, 0, 0, left, top, right, bottom),
        )

    @Test
    public fun foregroundPropertyConstantDiffersFromBackground() {
        assertEquals("foreground", FOREGROUND_PROPERTY)
        assertNotEquals(BACKGROUND_PROPERTY, FOREGROUND_PROPERTY)
    }

    @Test
    public fun createForegroundSlotDegradesSafelyBelowApi23() {
        assertNull(createForegroundSlot(null, sdkInt = 21))
        assertNull(createForegroundSlot(null, sdkInt = 22))
    }

    @Test
    public fun densityPackingDetectsBothDpiAndFloatDensityChanges() {
        val base = packForegroundDensityKey(320, 2.0f)
        assertEquals(base, packForegroundDensityKey(320, 2.0f))
        assertNotEquals("float-only density change must produce a new key", base, packForegroundDensityKey(320, 2.5f))
        assertNotEquals("dpi change must produce a new key", base, packForegroundDensityKey(480, 2.0f))
    }

    @Test
    public fun degradedNoOpSlotAndReleaseAreIdempotentAndSafe() {
        val slot = SlotBinding(NoOpForegroundSlot)
        val release = ForegroundSlotRelease(slot)
        assertNull(NoOpForegroundSlot.get())
        NoOpForegroundSlot.set(null)
        assertFalse(slot.isOwned)
        assertNull(slot.current())
        release.invoke()
        assertFalse(slot.isOwned)
        // Second invocation is a safe no-op.
        release.invoke()
        assertFalse(slot.isOwned)
        // A closed SlotBinding returns NOT_OWNED without invoking the factory.
        assertEquals(
            SlotBinding.Ensure.NOT_OWNED,
            slot.ensure(null, "k", 0L) { throw AssertionError("closed slot must not invoke factory") },
        )
    }

    @Test
    public fun combineRecipeFailureGuardsSelfSuppressionAndPromotesFatalError() {
        val same = IllegalStateException("same")
        assertEquals(same, combineRecipeFailure(same, same))

        val nonFatal = AssertionError("assertion")
        val fatal = LinkageError("fatal")
        val combined = combineRecipeFailure(nonFatal, fatal)
        assertEquals(fatal, combined)
        assertEquals(1, combined.suppressed.size)
        assertEquals(nonFatal, combined.suppressed[0])
        assertEquals(packRecipeDensityKey(420, 2.625f), packForegroundDensityKey(420, 2.625f))
    }

    @Test
    public fun backgroundAndForegroundReportNotOwnedWhenClosedBeforeFirstWrite() {
        val view = allocateUninit(View::class.java)
        @Suppress("UNCHECKED_CAST")
        val bindingStub = allocateUninit(PropertyBinding::class.java) as PropertyBinding<View, DrawingRecipe>

        // RecipeBackground closed before any write() via SlotRelease (session release/rebind/close path).
        val bgSlot = SlotBinding(NoOpForegroundSlot)
        val bgWriter = RecipeBackground.Writer(bgSlot, view)
        val bgRelease = SlotRelease(bgSlot, bgWriter.delegate)
        val background = RecipeBackground(bindingStub, bgRelease, bgWriter)
        assertTrue("unwritten open RecipeBackground reports isOwned == true", background.isOwned)
        try {
            background.reclaim()
            fail("reclaim before any write must fail")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("before any DrawingRecipe"))
        }
        bgRelease.invoke()
        assertFalse("closed-before-write RecipeBackground must report isOwned == false", background.isOwned)
        assertFalse("closed writer must not allow skipping", bgWriter.delegate.densityUnchanged())
        // Writing to a closed writer is a safe no-op without touching View resources.
        bgWriter.write(recipeWithOpticalInsets(0, 0, 0, 0))
        assertFalse(background.isOwned)
        try {
            background.reclaim()
            fail("reclaim after close must fail")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("after it has been closed"))
        }

        // Legacy 1.0.0 3-arg internal constructor (with BindingScope) also respects closed state.
        val legacyScope = BindingScope(1L)
        val legacySlot = SlotBinding(NoOpForegroundSlot)
        val legacyWriter = RecipeBackground.Writer(legacySlot, view)
        val legacyBg = RecipeBackground(bindingStub, legacyScope, legacyWriter)
        assertTrue(legacyBg.isOwned)
        legacyWriter.delegate.markClosed()
        legacyScope.close()
        assertFalse(legacyBg.isOwned)

        // RecipeForeground closed before any write() reports isOwned == false.
        val fgSlot = SlotBinding(NoOpForegroundSlot)
        val fgWriter = RecipeSlotWriter(fgSlot, view, NoOpForegroundSlot, supported = true)
        val fgRelease = SlotRelease(fgSlot, fgWriter)
        val foreground = RecipeForeground(bindingStub, fgRelease, fgWriter, isSupported = true)
        assertTrue("unwritten open RecipeForeground reports isOwned == true", foreground.isOwned)
        try {
            foreground.reclaim()
            fail("reclaim before any write must fail")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("before any DrawingRecipe"))
        }
        fgRelease.invoke()
        assertFalse("closed-before-write RecipeForeground must report isOwned == false", foreground.isOwned)
        try {
            foreground.reclaim()
            fail("reclaim after close must fail")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("after it has been closed"))
        }

        // Unsupported RecipeForeground reports isOwned == false and ignores reclaim.
        val unsupportedWriter = RecipeSlotWriter(SlotBinding(NoOpForegroundSlot), view, NoOpForegroundSlot, supported = false)
        val unsupportedFg = RecipeForeground(bindingStub, {}, unsupportedWriter, isSupported = false)
        assertFalse(unsupportedFg.isOwned)
        unsupportedFg.reclaim()
    }

    @Test
    public fun submitPreRejectsNonZeroOpticalInsetsForBothBackgroundAndForeground() {
        val view = allocateUninit(View::class.java)
        @Suppress("UNCHECKED_CAST")
        val bindingStub = allocateUninit(PropertyBinding::class.java) as PropertyBinding<View, DrawingRecipe>
        val bgWriter = RecipeBackground.Writer(SlotBinding(NoOpForegroundSlot), view)
        val background = RecipeBackground(bindingStub, {}, bgWriter)
        val fgWriter = RecipeSlotWriter(SlotBinding(NoOpForegroundSlot), view, NoOpForegroundSlot, supported = true)
        val foreground = RecipeForeground(bindingStub, {}, fgWriter, isSupported = true)

        // Zero optical insets passes validation cleanly.
        requireSupportedRecipe(recipeWithOpticalInsets(0, 0, 0, 0))

        val invalidRecipes = listOf(
            recipeWithOpticalInsets(1, 0, 0, 0),
            recipeWithOpticalInsets(0, 2, 0, 0),
            recipeWithOpticalInsets(0, 0, 3, 0),
            recipeWithOpticalInsets(0, 0, 0, 4),
        )
        for (recipe in invalidRecipes) {
            try {
                background.submit(recipe)
                fail("RecipeBackground.submit must reject non-zero optical insets synchronously")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("optical insets"))
            }
            try {
                foreground.submit(recipe)
                fail("RecipeForeground.submit must reject non-zero optical insets synchronously")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("optical insets"))
            }
        }
    }
}
