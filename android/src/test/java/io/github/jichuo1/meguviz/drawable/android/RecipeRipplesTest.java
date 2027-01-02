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

        // Transparent STATEFUL_SOLID (all entries and fallback alpha == 0) must not cast an opaque shadow.
        StateColorList transparentStates = new StateColorList(
                java.util.Arrays.asList(new StateSpec(0x010100a7), new StateSpec(-0x010100a7)),
                new int[] { 0x00FF0000, 0x0000FF00 });
        DrawingRecipe transparentStateful = DrawingRecipe.of(
                ShapeSpec.rectangle(), FillSpec.statefulSolid(transparentStates, 0x000000FF));
        assertEquals(0f, RecipeRipples.resolveOutlineAlpha(transparentStateful, 255), 0f);

        // Translucent STATEFUL_SOLID reports its maximum entry/fallback alpha scaled by drawableAlpha.
        StateColorList translucentStates = new StateColorList(
                java.util.Arrays.asList(new StateSpec(0x010100a7), new StateSpec(-0x010100a7)),
                new int[] { 0x40FF0000, 0x8000FF00 });
        DrawingRecipe translucentStateful = DrawingRecipe.of(
                ShapeSpec.rectangle(), FillSpec.statefulSolid(translucentStates, 0x000000FF));
        assertEquals(128 / 255f, RecipeRipples.resolveOutlineAlpha(translucentStateful, 255), 1e-6f);
        assertEquals(((128 * 128 + 127) / 255) / 255f,
                RecipeRipples.resolveOutlineAlpha(translucentStateful, 128), 1e-6f);

        // Transparent state entries with opaque fallback still use fallback alpha.
        DrawingRecipe opaqueFallback = DrawingRecipe.of(
                ShapeSpec.rectangle(), FillSpec.statefulSolid(transparentStates, 0xFF000000));
        assertEquals(1f, RecipeRipples.resolveOutlineAlpha(opaqueFallback, 255), 0f);
    }

    @Test public void maskRecipeCacheReusesEqualShapesAndHandlesCollisionsSafely() {
        ShapeSpec first = ShapeSpec.roundRect(Length.dp(12f), Length.dp(8f), Length.dp(4f), Length.dp(0f));
        ShapeSpec equal = ShapeSpec.roundRect(Length.dp(12f), Length.dp(8f), Length.dp(4f), Length.dp(0f));
        DrawingRecipe cached1 = RecipeRipples.maskRecipe(first);
        DrawingRecipe cached2 = RecipeRipples.maskRecipe(equal);
        org.junit.Assert.assertSame("equal shapes reuse cached mask recipe", cached1, cached2);

        // Populate more than 32 distinct shapes to exercise direct-mapped slot replacement safely.
        for (int i = 1; i <= 48; i++) {
            ShapeSpec distinct = ShapeSpec.roundRect(Length.dp(i));
            DrawingRecipe mask = RecipeRipples.maskRecipe(distinct);
            assertEquals(distinct, mask.shape());
            assertEquals(0xFFFFFFFF, mask.fill().color());
        }
        try {
            RecipeRipples.maskRecipe(null);
            fail("null shape must fail");
        } catch (NullPointerException expected) {
            assertEquals("shape", expected.getMessage());
        }
    }

    @Test public void asymmetricRadiiAndApi30OutlineIsolationContract() throws Exception {
        ShapeSpec asymmetric = ShapeSpec.roundRect(
                Length.dp(20f), Length.dp(10f), Length.dp(4f), Length.px(0f));
        float[] out = new float[8];
        org.junit.Assert.assertTrue(RecipeRipples.resolveAsymmetricRadii(asymmetric, 2f, 100f, 60f, out));
        assertEquals(40f, out[0], 1e-5f);
        assertEquals(40f, out[1], 1e-5f);
        assertEquals(20f, out[2], 1e-5f);
        assertEquals(20f, out[3], 1e-5f);
        assertEquals(8f, out[4], 1e-5f);
        assertEquals(8f, out[5], 1e-5f);
        assertEquals(0f, out[6], 1e-5f);
        assertEquals(0f, out[7], 1e-5f);

        // Overflowing DP component clamps cleanly instead of producing Infinity/NaN.
        ShapeSpec overflowing = ShapeSpec.roundRect(
                Length.dp(Float.MAX_VALUE), Length.dp(4f), Length.dp(0f), Length.dp(0f));
        org.junit.Assert.assertTrue(RecipeRipples.resolveAsymmetricRadii(overflowing, 2f, 100f, 40f, out));
        for (int i = 0; i < 8; i++) {
            org.junit.Assert.assertTrue("finite radius at " + i, !Float.isNaN(out[i]) && !Float.isInfinite(out[i]));
        }

        // Invalid shape or metrics return false cleanly.
        org.junit.Assert.assertFalse(RecipeRipples.resolveAsymmetricRadii(ShapeSpec.rectangle(), 2f, 100f, 40f, out));
        org.junit.Assert.assertFalse(RecipeRipples.resolveAsymmetricRadii(asymmetric, 0f, 100f, 40f, out));
        org.junit.Assert.assertFalse(RecipeRipples.resolveAsymmetricRadii(asymmetric, 2f, 0f, 40f, out));

        // Verify API 30 Outline.setPath call is isolated in nested RecipeRipples$Api30 class.
        java.lang.reflect.Method setPath = RecipeRipples.Api30.class.getDeclaredMethod(
                "setPath", android.graphics.Outline.class, android.graphics.Path.class);
        assertEquals(boolean.class, setPath.getReturnType());
        org.junit.Assert.assertTrue(java.lang.reflect.Modifier.isStatic(setPath.getModifiers()));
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
