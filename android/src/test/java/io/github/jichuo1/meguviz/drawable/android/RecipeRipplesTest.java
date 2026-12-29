// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import io.github.jichuo1.meguviz.drawable.model.StateSpec;

import java.util.Collections;
import org.junit.Test;

/** Pure JVM unit tests for {@link RecipeRipples} geometry, mask derivation and argument validation. */
public final class RecipeRipplesTest {
    @Test public void maskRecipePreservesShapeWithOpaqueWhiteFillAndNoStroke() {
        ShapeSpec shape = ShapeSpec.roundRect(Length.dp(20f));
        DrawingRecipe mask = RecipeRipples.maskRecipe(shape);
        assertEquals(shape, mask.shape());
        assertEquals(FillSpec.Kind.SOLID, mask.fill().kind());
        assertEquals(0xFFFFFFFF, mask.fill().color());
        assertNull(mask.stroke());
    }

    @Test public void outlineKindsCoverConvexAndAsymmetricShapes() {
        assertEquals(RecipeRipples.OUTLINE_EMPTY,
                RecipeRipples.resolveOutlineKind(ShapeSpec.rectangle(), 2f, 0f, 40f));
        assertEquals(RecipeRipples.OUTLINE_EMPTY,
                RecipeRipples.resolveOutlineKind(ShapeSpec.rectangle(), 2f, 40f, -1f));
        assertEquals(RecipeRipples.OUTLINE_RECT,
                RecipeRipples.resolveOutlineKind(ShapeSpec.rectangle(), 2f, 80f, 40f));
        assertEquals(RecipeRipples.OUTLINE_OVAL,
                RecipeRipples.resolveOutlineKind(ShapeSpec.ellipse(), 2f, 80f, 40f));
        assertEquals(RecipeRipples.OUTLINE_RECT,
                RecipeRipples.resolveOutlineKind(ShapeSpec.roundRect(Length.px(0f)), 2f, 80f, 40f));
        assertEquals(RecipeRipples.OUTLINE_ROUND_RECT,
                RecipeRipples.resolveOutlineKind(ShapeSpec.roundRect(Length.dp(12f)), 2f, 80f, 40f));

        ShapeSpec asymmetric = ShapeSpec.roundRect(
                Length.dp(12f), Length.dp(12f), Length.dp(4f), Length.dp(4f),
                Length.dp(12f), Length.dp(12f), Length.dp(4f), Length.dp(4f));
        assertEquals(RecipeRipples.OUTLINE_EMPTY,
                RecipeRipples.resolveOutlineKind(asymmetric, 2f, 80f, 40f));
        assertEquals(-1f, RecipeRipples.resolveOutlineRadius(asymmetric, 2f, 80f, 40f), 0f);
    }

    @Test public void outlineRadiusResolvesUnitsClampsAndHandlesOverflow() {
        assertEquals(24f,
                RecipeRipples.resolveOutlineRadius(ShapeSpec.roundRect(Length.dp(12f)), 2f, 100f, 80f), 0f);
        assertEquals(20f,
                RecipeRipples.resolveOutlineRadius(ShapeSpec.roundRect(Length.dp(50f)), 2f, 100f, 40f), 0f);
        assertEquals(15f,
                RecipeRipples.resolveOutlineRadius(ShapeSpec.roundRect(Length.px(15f)), 3f, 100f, 80f), 0f);
        assertEquals(10f,
                RecipeRipples.resolveOutlineRadius(
                        ShapeSpec.roundRect(Length.boundsFraction(0.25f, Length.Axis.HEIGHT)),
                        1f, 100f, 40f), 0f);
        // Mixed units that resolve equal at density=2 still yield a uniform rounded outline.
        ShapeSpec equalAtDensity2 = ShapeSpec.roundRect(
                Length.dp(6f), Length.px(12f), Length.dp(6f), Length.px(12f),
                Length.dp(6f), Length.px(12f), Length.dp(6f), Length.px(12f));
        assertEquals(RecipeRipples.OUTLINE_ROUND_RECT,
                RecipeRipples.resolveOutlineKind(equalAtDensity2, 2f, 100f, 80f));
        assertEquals(12f, RecipeRipples.resolveOutlineRadius(equalAtDensity2, 2f, 100f, 80f), 0f);

        // Overflowing DP * density clamps cleanly to half the shorter edge instead of Infinity.
        assertEquals(20f,
                RecipeRipples.resolveOutlineRadius(
                        ShapeSpec.roundRect(Length.dp(Float.MAX_VALUE)), 2f, 100f, 40f), 0f);

        // Invalid densities (<= 0, NaN, Infinity) must yield empty outline / -1f even for uniform shapes.
        float[] badDensities = { 0f, -2f, Float.NaN, Float.POSITIVE_INFINITY };
        ShapeSpec uniformRound = ShapeSpec.roundRect(Length.dp(12f));
        for (int i = 0; i < badDensities.length; i++) {
            assertEquals(RecipeRipples.OUTLINE_EMPTY,
                    RecipeRipples.resolveOutlineKind(uniformRound, badDensities[i], 100f, 40f));
            assertEquals(-1f,
                    RecipeRipples.resolveOutlineRadius(uniformRound, badDensities[i], 100f, 40f), 0f);
        }
    }

    @Test public void outlineAlphaDistinguishesOpaqueTransparentMaskOnlyAndStateful() {
        DrawingRecipe opaque = DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(0xFF336699));
        DrawingRecipe transparent = DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(0x00336699));
        DrawingRecipe half = DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(0x80336699));
        StateColorList states = new StateColorList(Collections.singletonList(new StateSpec()), new int[] { 0xFF00FF00 });
        DrawingRecipe stateful = DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.statefulSolid(states, 0xFF0000FF));

        assertEquals(0f, RecipeRipples.resolveOutlineAlpha(null, 255), 0f);
        assertEquals(1f, RecipeRipples.resolveOutlineAlpha(opaque, 255), 0f);
        assertEquals(0f, RecipeRipples.resolveOutlineAlpha(opaque, 0), 0f);
        assertEquals(0f, RecipeRipples.resolveOutlineAlpha(transparent, 255), 0f);
        assertEquals(128 / 255f, RecipeRipples.resolveOutlineAlpha(half, 255), 1e-6f);
        assertEquals(1f, RecipeRipples.resolveOutlineAlpha(stateful, 255), 0f);
        assertEquals(128 / 255f, RecipeRipples.resolveOutlineAlpha(stateful, 128), 1e-6f);
    }

    @Test public void argumentValidationRejectsNullAndInvalidDensityBeforeFrameworkCalls() {
        try {
            RecipeRipples.create((RecipeDrawable) null, 0x33000000);
            fail("null content must fail");
        } catch (NullPointerException expected) {
            assertEquals("content", expected.getMessage());
        }
        try {
            RecipeRipples.forView(null, DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.solid(0xFFFFFFFF)), 0x33000000);
            fail("null view must fail");
        } catch (NullPointerException expected) {
            assertEquals("view", expected.getMessage());
        }
        DrawingRecipe valid = DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.solid(0xFFFFFFFF));
        float[] badDensities = { 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY };
        for (int i = 0; i < badDensities.length; i++) {
            try {
                RecipeRipples.create(valid, badDensities[i], 0x33000000);
                fail("invalid density must fail: " + badDensities[i]);
            } catch (IllegalArgumentException expected) {
                // expected
            }
            try {
                RecipeRipples.maskOnly(ShapeSpec.ellipse(), badDensities[i], 0x33000000);
                fail("invalid density must fail for maskOnly: " + badDensities[i]);
            } catch (IllegalArgumentException expected) {
                // expected
            }
        }
    }
}
