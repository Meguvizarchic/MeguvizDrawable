// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.compose

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** Pure-JVM regression tests for [DrawableState.copy] and the 7-bit static state-set table. */
public class DrawableStateTest {
    @Test
    public fun copyReturnsThisWhenUnchangedAndUpdatesSingleFlagsCleanly() {
        val base = DrawableState(
            enabled = true,
            focused = false,
            pressed = true,
            hovered = false,
            selected = true,
            checked = false,
            activated = true,
        )
        assertSame("no-op copy() must return this without allocating", base, base.copy())
        assertSame(
            "matching explicit copy() must return this without allocating",
            base,
            base.copy(
                enabled = true,
                focused = false,
                pressed = true,
                hovered = false,
                selected = true,
                checked = false,
                activated = true,
            ),
        )

        val disabled = base.copy(enabled = false)
        assertNotEquals(base, disabled)
        assertEquals(false, disabled.enabled)
        assertEquals(base.pressed, disabled.pressed)
        assertEquals(base.selected, disabled.selected)
        assertEquals(base.activated, disabled.activated)

        val focused = base.copy(focused = true)
        assertEquals(true, focused.focused)
        assertEquals(base.enabled, focused.enabled)

        val unpressed = base.copy(pressed = false)
        assertEquals(false, unpressed.pressed)

        val hovered = base.copy(hovered = true)
        assertEquals(true, hovered.hovered)

        val unselected = base.copy(selected = false)
        assertEquals(false, unselected.selected)

        val checked = base.copy(checked = true)
        assertEquals(true, checked.checked)

        val deactivated = base.copy(activated = false)
        assertEquals(false, deactivated.activated)

        assertEquals(base, disabled.copy(enabled = true))
        assertEquals(base.hashCode(), disabled.copy(enabled = true).hashCode())
    }

    @Test
    public fun sharedStateSetIsZeroAllocTableWhilePublicStateSetDefensivelyCopies() {
        val pressed = DrawableState(pressed = true)
        val equalPressed = DrawableState.Default.copy(pressed = true)

        val shared1 = pressed.sharedStateSet()
        val shared2 = equalPressed.sharedStateSet()
        assertSame("equal states share the same static IntArray entry", shared1, shared2)

        val public1 = pressed.stateSet
        val public2 = pressed.stateSet
        assertNotSame("public stateSet returns a fresh defensive copy", public1, public2)
        assertNotSame("public stateSet never leaks the shared table array", shared1, public1)
        assertArrayEquals(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            public1,
        )

        // Mutating the public array must never corrupt the static lookup table.
        public1[0] = 0
        assertArrayEquals(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            pressed.sharedStateSet(),
        )
        assertArrayEquals(
            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
            pressed.stateSet,
        )
    }

    @Test
    public fun all128FlagCombinationsMapDeterministicallyInPlatformOrder() {
        for (mask in 0 until 128) {
            val state = DrawableState(
                enabled = (mask and (1 shl 0)) != 0,
                focused = (mask and (1 shl 1)) != 0,
                pressed = (mask and (1 shl 2)) != 0,
                hovered = (mask and (1 shl 3)) != 0,
                selected = (mask and (1 shl 4)) != 0,
                checked = (mask and (1 shl 5)) != 0,
                activated = (mask and (1 shl 6)) != 0,
            )
            val expected = ArrayList<Int>(7)
            if (state.enabled) expected.add(android.R.attr.state_enabled)
            if (state.focused) expected.add(android.R.attr.state_focused)
            if (state.pressed) expected.add(android.R.attr.state_pressed)
            if (state.hovered) expected.add(android.R.attr.state_hovered)
            if (state.selected) expected.add(android.R.attr.state_selected)
            if (state.checked) expected.add(android.R.attr.state_checked)
            if (state.activated) expected.add(android.R.attr.state_activated)

            val expectedArray = IntArray(expected.size) { expected[it] }
            assertArrayEquals("mask=$mask", expectedArray, state.sharedStateSet())
            assertArrayEquals("mask=$mask", expectedArray, state.stateSet)
            assertSame("mask=$mask repeated lookup reuses entry", state.sharedStateSet(), state.sharedStateSet())
        }
    }
}
