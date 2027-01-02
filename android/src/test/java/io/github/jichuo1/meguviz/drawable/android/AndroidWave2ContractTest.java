// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ComponentCallbacks2;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.view.View;

import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache;
import io.github.jichuo1.meguviz.drawable.core.StateMatcher;
import io.github.jichuo1.meguviz.drawable.core.StateMatcherCache;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import io.github.jichuo1.meguviz.drawable.model.StateSpec;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.Test;

/**
 * Pure-JVM regression tests covering Wave 2 {@code :android} contracts:
 * {@link RecipeDrawable} matcher short-circuit &amp; {@code >16..<=64}-ID promotion,
 * {@link BitmapWeigher} API 34 Gainmap isolation, {@link DrawableMemoryPolicies} window budget &amp;
 * trim routing, {@link OwnedDrawableWrapper} {@code setAlpha}/{@code setHotspot} validation, and
 * 1-arg {@link ViewSlots#background(View)}.
 */
public final class AndroidWave2ContractTest {
    private static Object allocateUninit(Class<?> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        return allocateInstance.invoke(unsafe, type);
    }

    private static StateColorList distinctRules(int count) {
        List<StateSpec> specs = new ArrayList<StateSpec>(count);
        int[] colors = new int[count];
        for (int i = 0; i < count; i++) {
            specs.add(new StateSpec(0x01010000 + i));
            colors[i] = 0xFF000000 | (i + 1);
        }
        return new StateColorList(specs, colors);
    }

    private static RecipeDrawable allocateRecipeDrawable(DrawingRecipe recipe, Object sharedMatcher) throws Exception {
        RecipeDrawable drawable = (RecipeDrawable) allocateUninit(RecipeDrawable.class);
        Field recipeField = RecipeDrawable.class.getDeclaredField("recipe");
        recipeField.setAccessible(true);
        recipeField.set(drawable, recipe);
        if (sharedMatcher != null) {
            Field sharedField = RecipeDrawable.class.getDeclaredField("sharedMatcher");
            sharedField.setAccessible(true);
            sharedField.set(drawable, sharedMatcher);
        }
        return drawable;
    }

    @Test public void recipeDrawableSingleRuleShortCircuitsWithoutTouchingSharedCache() throws Exception {
        StateMatcherCache.shared().clear();
        StateColorList single = new StateColorList(
                Collections.singletonList(new StateSpec(0x010100a7)),
                new int[] { 0xFFFF0000 });
        DrawingRecipe recipe = DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.statefulSolid(single, 0xFF0000FF));
        RecipeDrawable drawable = allocateRecipeDrawable(recipe, null);

        Method stateMatcher = RecipeDrawable.class.getDeclaredMethod("stateMatcher");
        stateMatcher.setAccessible(true);
        assertNull(stateMatcher.invoke(drawable));
        assertEquals("rules.size() <= 1 must not enter StateMatcherCache.shared()",
                0, StateMatcherCache.shared().size());

        Field resolved = RecipeDrawable.class.getDeclaredField("stateMatcherResolved");
        resolved.setAccessible(true);
        assertTrue(resolved.getBoolean(drawable));
    }

    @Test public void recipeDrawablePromotesBitmaskMatcherFor17To64IdsAndSharesAcrossClones() throws Exception {
        StateMatcherCache.shared().clear();
        StateColorList rules20 = distinctRules(20);
        DrawingRecipe recipe20 = DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.statefulSolid(rules20, 0xFF000000));
        RecipeDrawable first = allocateRecipeDrawable(recipe20, null);

        Method stateMatcher = RecipeDrawable.class.getDeclaredMethod("stateMatcher");
        Method ensureShared = RecipeDrawable.class.getDeclaredMethod("ensureSharedMatcher");
        stateMatcher.setAccessible(true);
        ensureShared.setAccessible(true);

        // Simulate ConstantState clone sharing the same MatcherCell before promotion.
        Object sharedCell = ensureShared.invoke(first);
        assertNotNull(sharedCell);
        RecipeDrawable clone = allocateRecipeDrawable(recipe20, sharedCell);

        // First state change: StateMatcherCache returns null (>16 IDs), defers without building.
        assertNull("1st state change defers promotion", stateMatcher.invoke(first));
        assertEquals(0, StateMatcherCache.shared().size());
        Field deferredField = RecipeDrawable.class.getDeclaredField("stateMatcherDeferred");
        Field resolvedField = RecipeDrawable.class.getDeclaredField("stateMatcherResolved");
        deferredField.setAccessible(true);
        resolvedField.setAccessible(true);
        assertTrue(deferredField.getBoolean(first));
        assertFalse(resolvedField.getBoolean(first));

        // Second state change: promotes bitmask PreparedMatcher into shared MatcherCell (never MODE_DIRECT).
        StateMatcher.PreparedMatcher promoted = (StateMatcher.PreparedMatcher) stateMatcher.invoke(first);
        assertNotNull("2nd state change promotes bitmask PreparedMatcher for 20 distinct IDs", promoted);
        assertTrue(resolvedField.getBoolean(first));

        Field modeField = StateMatcher.PreparedMatcher.class.getDeclaredField("mode");
        Field directModeField = StateMatcher.PreparedMatcher.class.getDeclaredField("MODE_DIRECT");
        Field tableField = StateMatcher.PreparedMatcher.class.getDeclaredField("table");
        modeField.setAccessible(true);
        directModeField.setAccessible(true);
        tableField.setAccessible(true);
        assertTrue("promoted matcher must use bitmask mode, never MODE_DIRECT",
                modeField.getInt(promoted) != directModeField.getInt(null));
        assertNull("promoted >16-ID matcher has no short[] table", tableField.get(promoted));
        assertEquals(19, promoted.matchIndex(new int[] { 0x01010000 + 19 }));
        assertEquals(-1, promoted.matchIndex(new int[] { 0x01020000 }));

        // Clone immediately picks up the promoted matcher on its very first state change.
        StateMatcher.PreparedMatcher fromClone = (StateMatcher.PreparedMatcher) stateMatcher.invoke(clone);
        assertSame("clone reuses ConstantState-shared promoted PreparedMatcher", promoted, fromClone);
    }

    @Test public void recipeDrawableRefusesPromotionAbove64DistinctIdsAndNeverCreatesDirectWrapper() throws Exception {
        StateMatcherCache.shared().clear();
        StateColorList rules65 = distinctRules(65);
        DrawingRecipe recipe65 = DrawingRecipe.of(ShapeSpec.rectangle(), FillSpec.statefulSolid(rules65, 0xFF000000));
        RecipeDrawable first = allocateRecipeDrawable(recipe65, null);

        Method stateMatcher = RecipeDrawable.class.getDeclaredMethod("stateMatcher");
        Method ensureShared = RecipeDrawable.class.getDeclaredMethod("ensureSharedMatcher");
        stateMatcher.setAccessible(true);
        ensureShared.setAccessible(true);
        Object sharedCell = ensureShared.invoke(first);
        RecipeDrawable clone = allocateRecipeDrawable(recipe65, sharedCell);

        assertNull(stateMatcher.invoke(first));
        assertNull("65 distinct IDs must stay direct without creating MODE_DIRECT wrapper",
                stateMatcher.invoke(first));

        Field resolvedField = RecipeDrawable.class.getDeclaredField("stateMatcherResolved");
        Field matcherField = RecipeDrawable.class.getDeclaredField("stateMatcher");
        resolvedField.setAccessible(true);
        matcherField.setAccessible(true);
        assertTrue(resolvedField.getBoolean(first));
        assertNull(matcherField.get(first));

        // Clone immediately observes MATCHER_DIRECT_ONLY on first lookup.
        assertNull(stateMatcher.invoke(clone));
        assertTrue(resolvedField.getBoolean(clone));

        // 64 reachable IDs followed by a wildcard and unreachable IDs still fits bitmask promotion.
        List<StateSpec> specs = new ArrayList<StateSpec>();
        int[] colors = new int[70];
        for (int i = 0; i < 64; i++) {
            specs.add(new StateSpec(0x01010000 + i));
            colors[i] = i;
        }
        specs.add(new StateSpec()); // wildcard terminates reachable scan at 64
        colors[64] = 64;
        for (int i = 65; i < 70; i++) {
            specs.add(new StateSpec(0x01020000 + i));
            colors[i] = i;
        }
        Method fits = RecipeDrawable.class.getDeclaredMethod("fitsBitmaskMatcher", StateColorList.class);
        fits.setAccessible(true);
        assertTrue((Boolean) fits.invoke(null, new StateColorList(specs, colors)));
    }

    @Test public void bitmapWeigherRejectsNullAndIsolatesApi34GainmapLookup() throws Exception {
        try {
            BitmapWeigher.INSTANCE.weigh(null);
            fail("null bitmap must throw NPE");
        } catch (NullPointerException expected) {
            assertEquals("bitmap", expected.getMessage());
        }
        Method gainmapBytes = BitmapWeigher.Api34.class.getDeclaredMethod("gainmapBytes", Bitmap.class);
        assertEquals(long.class, gainmapBytes.getReturnType());
        assertTrue(Modifier.isStatic(gainmapBytes.getModifiers()));
    }

    @Test @SuppressWarnings("deprecation")
    public void drawableMemoryPoliciesBudgetFormulaAndTrimRouting() {
        // Standard device: 1080x2400 screen bytes (20,736,000) < 20% of 256 MiB (53,687,091) -> screen cap wins.
        assertEquals(2L * 1080L * 2400L * 4L,
                DrawableMemoryPolicies.computeBudgetBytes(1080, 2400, 256L << 20, false));
        // Low-RAM device: 12% of 64 MiB (8,053,063) < 20,736,000 -> low-RAM heap share wins.
        assertEquals((long) Math.floor((64L << 20) * 0.12),
                DrawableMemoryPolicies.computeBudgetBytes(1080, 2400, 64L << 20, true));
        // Overflow guard on huge dimensions + non-positive clamping.
        long overflowSafe = DrawableMemoryPolicies.computeBudgetBytes(
                Integer.MAX_VALUE, Integer.MAX_VALUE, 128L << 20, false);
        assertEquals((long) Math.floor((128L << 20) * 0.20), overflowSafe);
        assertEquals(1L, DrawableMemoryPolicies.computeBudgetBytes(0, -10, 1L, true));

        try {
            DrawableMemoryPolicies.recommendedCacheWeightBytes(null);
            fail("null context must fail");
        } catch (NullPointerException expected) {
            assertEquals("context", expected.getMessage());
        }
        try {
            DrawableMemoryPolicies.bindTrimCallbacks(null, null);
            fail("null context must fail");
        } catch (NullPointerException expected) {
            assertEquals("context", expected.getMessage());
        }

        // Trim routing across FlightCache and StateMatcherCache.
        Executor immediate = new Executor() {
            @Override public void execute(Runnable command) { command.run(); }
        };
        FlightCache.OwnerPoster immediatePoster = new FlightCache.OwnerPoster() {
            @Override public boolean post(Runnable task) { task.run(); return true; }
        };
        FlightCache<String, String> flightCache = FlightCache.<String, String>builder(immediate, immediatePoster)
                .maxEntries(64).maxWeight(1000L).weigher((v) -> 100L).build();
        StateMatcherCache matcherCache = new StateMatcherCache(1L << 20);
        try {
            for (int i = 0; i < 8; i++) {
                final String val = "v" + i;
                flightCache.computeNow("k" + i, (k, c) -> val);
                matcherCache.acquire(new StateColorList(
                        Arrays.asList(new StateSpec(0x01010000 + i), new StateSpec(-(0x01010000 + i))),
                        new int[] { 1, 2 }));
            }
            assertEquals(800L, flightCache.stats().weight);
            assertEquals(8, matcherCache.size());

            // Mild running-moderate does not evict.
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, flightCache, matcherCache);
            assertEquals(800L, flightCache.stats().weight);
            assertEquals(8, matcherCache.size());

            // UI_HIDDEN halves both caches.
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, flightCache, matcherCache);
            assertTrue(flightCache.stats().weight <= 400L);
            assertTrue(matcherCache.size() <= 4);

            // RUNNING_CRITICAL quarters remaining weight.
            long beforeCriticalFlight = flightCache.stats().weight;
            long beforeCriticalMatcher = matcherCache.weight();
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, flightCache, matcherCache);
            assertTrue(flightCache.stats().weight <= beforeCriticalFlight / 4L);
            assertTrue(matcherCache.weight() <= beforeCriticalMatcher / 4L);

            // COMPLETE clears both caches completely.
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE, flightCache, matcherCache);
            assertEquals(0L, flightCache.stats().weight);
            assertEquals(0, matcherCache.size());
            assertEquals(0L, matcherCache.weight());

            // Closed FlightCache and null caches are safe no-ops.
            flightCache.close();
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE, flightCache, null);
            DrawableMemoryPolicies.applyTrimLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, null, null);
        } catch (Exception failure) {
            throw new AssertionError(failure);
        } finally {
            flightCache.close();
        }
    }

    @Test public void ownedDrawableWrapperValidatesSetAlphaAndSetHotspot() throws Exception {
        OwnedDrawableWrapper wrapper = (OwnedDrawableWrapper) allocateUninit(OwnedDrawableWrapper.class);
        Field ownerField = OwnedDrawableWrapper.class.getDeclaredField("owner");
        ownerField.setAccessible(true);
        ownerField.set(wrapper, Thread.currentThread());

        // Valid alpha bounds.
        wrapper.setAlpha(0);
        assertEquals(0, wrapper.getAlpha());
        wrapper.setAlpha(128);
        assertEquals(128, wrapper.getAlpha());
        wrapper.setAlpha(255);
        assertEquals(255, wrapper.getAlpha());

        // Out-of-range alpha rejected.
        int[] badAlphas = { -1, -255, 256, Integer.MAX_VALUE };
        for (int bad : badAlphas) {
            try {
                wrapper.setAlpha(bad);
                fail("alpha " + bad + " must be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("alpha"));
            }
        }

        // Valid finite hotspot succeeds; non-finite hotspot rejected.
        wrapper.setHotspot(12.5f, -4.0f);
        float[][] badHotspots = {
                { Float.NaN, 0f },
                { 0f, Float.NaN },
                { Float.POSITIVE_INFINITY, 1f },
                { 1f, Float.NEGATIVE_INFINITY },
        };
        for (float[] pair : badHotspots) {
            try {
                wrapper.setHotspot(pair[0], pair[1]);
                fail("non-finite hotspot must be rejected: " + Arrays.toString(pair));
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("hotspot"));
            }
        }
    }

    @Test public void viewSlotsOneArgBackgroundDefaultsToPreserveHost() throws Exception {
        try {
            ViewSlots.background(null);
            fail("null view must throw NPE");
        } catch (NullPointerException expected) {
            assertEquals("view", expected.getMessage());
        }
        View fakeView = (View) allocateUninit(View.class);
        SlotBinding.Slot<Drawable> slot = ViewSlots.background(fakeView);
        assertNotNull(slot);
        Field preserveField = slot.getClass().getDeclaredField("preservePadding");
        preserveField.setAccessible(true);
        assertTrue("1-arg ViewSlots.background(View) must default to PRESERVE_HOST",
                preserveField.getBoolean(slot));
    }
}
