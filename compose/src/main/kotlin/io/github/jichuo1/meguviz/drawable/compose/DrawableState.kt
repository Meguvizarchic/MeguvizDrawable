// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.compose

import androidx.compose.runtime.Immutable

/**
 * The Android drawable state flags a recipe's stateful fills can react to, expressed as
 * values so that Compose can compare them. Only flags that are set appear in
 * [stateSet], exactly as in a View's drawable state; a recipe rule that requires a flag to be
 * absent matches when it is false here.
 */
@Immutable
public class DrawableState(
    public val enabled: Boolean = true,
    public val focused: Boolean = false,
    public val pressed: Boolean = false,
    public val hovered: Boolean = false,
    public val selected: Boolean = false,
    public val checked: Boolean = false,
    public val activated: Boolean = false,
) {
    /**
     * Returns a copy of this [DrawableState] with any specified flags replaced. Returns `this`
     * without allocating when all flags match.
     */
    public fun copy(
        enabled: Boolean = this.enabled,
        focused: Boolean = this.focused,
        pressed: Boolean = this.pressed,
        hovered: Boolean = this.hovered,
        selected: Boolean = this.selected,
        checked: Boolean = this.checked,
        activated: Boolean = this.activated,
    ): DrawableState =
        if (enabled == this.enabled && focused == this.focused && pressed == this.pressed &&
            hovered == this.hovered && selected == this.selected && checked == this.checked &&
            activated == this.activated
        ) {
            this
        } else {
            DrawableState(
                enabled = enabled,
                focused = focused,
                pressed = pressed,
                hovered = hovered,
                selected = selected,
                checked = checked,
                activated = activated,
            )
        }

    private fun stateMask(): Int {
        var mask = 0
        if (enabled) mask = mask or MASK_ENABLED
        if (focused) mask = mask or MASK_FOCUSED
        if (pressed) mask = mask or MASK_PRESSED
        if (hovered) mask = mask or MASK_HOVERED
        if (selected) mask = mask or MASK_SELECTED
        if (checked) mask = mask or MASK_CHECKED
        if (activated) mask = mask or MASK_ACTIVATED
        return mask
    }

    /**
     * Returns a shared, read-only state array from the static 7-bit lookup table for internal
     * bridge callers that never mutate or expose the array (such as [RecipePainter]).
     */
    internal fun sharedStateSet(): IntArray = STATE_SET_TABLE[stateMask()]

    /**
     * Returns a freshly sized Android drawable state array containing only the enabled flags
     * (allocated once to exact length). Callers must not mutate or share the returned array across
     * owners.
     */
    public val stateSet: IntArray
        get() = STATE_SET_TABLE[stateMask()].clone()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return other is DrawableState && enabled == other.enabled && focused == other.focused &&
            pressed == other.pressed && hovered == other.hovered && selected == other.selected &&
            checked == other.checked && activated == other.activated
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + focused.hashCode()
        result = 31 * result + pressed.hashCode()
        result = 31 * result + hovered.hashCode()
        result = 31 * result + selected.hashCode()
        result = 31 * result + checked.hashCode()
        return 31 * result + activated.hashCode()
    }

    override fun toString(): String =
        "DrawableState(enabled=$enabled, focused=$focused, pressed=$pressed, hovered=$hovered, " +
            "selected=$selected, checked=$checked, activated=$activated)"

    public companion object {
        /** Enabled and nothing else, like a plain View. */
        public val Default: DrawableState = DrawableState()
    }
}

private const val MASK_ENABLED: Int = 1 shl 0
private const val MASK_FOCUSED: Int = 1 shl 1
private const val MASK_PRESSED: Int = 1 shl 2
private const val MASK_HOVERED: Int = 1 shl 3
private const val MASK_SELECTED: Int = 1 shl 4
private const val MASK_CHECKED: Int = 1 shl 5
private const val MASK_ACTIVATED: Int = 1 shl 6

private val STATE_SET_TABLE: Array<IntArray> = Array(1 shl 7) { mask ->
    val buffer = IntArray(Integer.bitCount(mask))
    var index = 0
    if (mask and MASK_ENABLED != 0) buffer[index++] = android.R.attr.state_enabled
    if (mask and MASK_FOCUSED != 0) buffer[index++] = android.R.attr.state_focused
    if (mask and MASK_PRESSED != 0) buffer[index++] = android.R.attr.state_pressed
    if (mask and MASK_HOVERED != 0) buffer[index++] = android.R.attr.state_hovered
    if (mask and MASK_SELECTED != 0) buffer[index++] = android.R.attr.state_selected
    if (mask and MASK_CHECKED != 0) buffer[index++] = android.R.attr.state_checked
    if (mask and MASK_ACTIVATED != 0) buffer[index++] = android.R.attr.state_activated
    buffer
}
