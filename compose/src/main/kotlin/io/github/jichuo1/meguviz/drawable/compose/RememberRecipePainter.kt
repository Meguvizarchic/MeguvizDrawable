// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe

/**
 * Remembers a [RecipePainter] for [recipe] at the current [LocalDensity].
 *
 * A different [recipe] (by value), display density, or [mirrorInRtl] creates a new painter and
 * closes the previous one when the composition forgets it; [state] changes update the existing
 * painter in place without recreating the underlying [RecipeDrawable]. Pair with
 * `Modifier.paint(painter, contentScale = ContentScale.FillBounds)` for View-like fill bounds.
 */
@Composable
public fun rememberRecipePainter(
    recipe: DrawingRecipe,
    state: DrawableState = DrawableState.Default,
    mirrorInRtl: Boolean = false,
): Painter {
    val density = LocalDensity.current.density
    val painter = remember(recipe, density, mirrorInRtl) { RecipePainter(recipe, density, mirrorInRtl, state) }
    if (painter.state != state) {
        SideEffect { painter.state = state }
    }
    return painter
}
