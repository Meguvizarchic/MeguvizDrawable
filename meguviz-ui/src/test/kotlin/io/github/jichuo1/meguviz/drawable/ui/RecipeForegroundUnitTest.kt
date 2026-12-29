// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.ui

import io.github.jichuo1.meguviz.drawable.binding.SlotBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure JVM unit tests for [RecipeForeground] API-level degradation, density packing and release lifecycle. */
public class RecipeForegroundUnitTest {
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
}
