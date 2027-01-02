// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.res.Configuration;
import android.util.DisplayMetrics;

import io.github.jichuo1.meguviz.drawable.cache.FlightCache;
import io.github.jichuo1.meguviz.drawable.core.StateMatcherCache;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure Android SDK helpers for sizing a byte-capped {@link FlightCache} from screen dimensions and
 * device memory class, and binding {@link ComponentCallbacks2} trim signals to both a
 * {@link FlightCache} and {@link StateMatcherCache#shared()}.
 *
 * <p>Compatible with {@code minSdk 21} with zero AndroidX or third-party dependencies.</p>
 */
public final class DrawableMemoryPolicies {
    private static final long BYTES_PER_MIB = 1024L * 1024L;
    private static final double LOW_RAM_HEAP_RATIO = 0.12;
    private static final double STANDARD_HEAP_RATIO = 0.20;

    private DrawableMemoryPolicies() {}

    /**
     * Computes a recommended cache byte budget from the display pixel dimensions and application
     * memory class: {@code min(2L * W * H * 4L, (lowRam ? 0.12 : 0.20) * memClassBytes)}, clamped
     * to at least {@code 1L} so it can be passed directly to {@link FlightCache.Builder#maxWeight}.
     *
     * @throws NullPointerException if {@code context} is null
     */
    public static long recommendedCacheWeightBytes(Context context) {
        if (context == null) throw new NullPointerException("context");
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int width = metrics != null ? metrics.widthPixels : 1;
        int height = metrics != null ? metrics.heightPixels : 1;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        boolean lowRam = am != null && am.isLowRamDevice();
        long memClassBytes = am != null
                ? Math.max(1L, (long) am.getMemoryClass()) * BYTES_PER_MIB
                : Math.max(1L, Runtime.getRuntime().maxMemory());
        return computeBudgetBytes(width, height, memClassBytes, lowRam);
    }

    /** Package-private pure calculation for JVM unit testing. */
    static long computeBudgetBytes(int widthPixels, int heightPixels, long memoryClassBytes, boolean lowRam) {
        long w = widthPixels > 0 ? widthPixels : 1L;
        long h = heightPixels > 0 ? heightPixels : 1L;
        long screenBytes;
        if (h > Long.MAX_VALUE / 8L / w) {
            screenBytes = Long.MAX_VALUE;
        } else {
            screenBytes = 2L * w * h * 4L;
        }
        long safeMem = memoryClassBytes > 0L ? memoryClassBytes : 1L;
        double ratio = lowRam ? LOW_RAM_HEAP_RATIO : STANDARD_HEAP_RATIO;
        long heapShare = (long) Math.floor(safeMem * ratio);
        long budget = Math.min(screenBytes, heapShare);
        return budget > 0L ? budget : 1L;
    }

    /**
     * Registers a {@link ComponentCallbacks2} listener on the application {@link Context} that
     * trims both {@code cache} (held weakly to prevent leaking closed caches) and
     * {@link StateMatcherCache#shared()} in response to system memory pressure.
     *
     * @return an idempotent handle that unregisters the callbacks when closed
     * @throws NullPointerException if {@code context} or {@code cache} is null
     */
    public static AutoCloseable bindTrimCallbacks(Context context, FlightCache<?, ?> cache) {
        if (context == null) throw new NullPointerException("context");
        if (cache == null) throw new NullPointerException("cache");
        Context app = context.getApplicationContext();
        Context target = app != null ? app : context;
        TrimBinding binding = new TrimBinding(target, cache, StateMatcherCache.shared());
        target.registerComponentCallbacks(binding);
        return binding;
    }

    /** Package-private trim routing for JVM unit testing. */
    @SuppressWarnings("deprecation")
    static void applyTrimLevel(int level, FlightCache<?, ?> cache, StateMatcherCache matcherCache) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            clearCaches(cache, matcherCache);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            trimCaches(cache, matcherCache, 4L);
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            trimCaches(cache, matcherCache, 2L);
        }
    }

    private static void clearCaches(FlightCache<?, ?> cache, StateMatcherCache matcherCache) {
        if (cache != null && !cache.isClosed()) {
            cache.clear();
        }
        if (matcherCache != null) {
            matcherCache.clear();
        }
    }

    private static void trimCaches(FlightCache<?, ?> cache, StateMatcherCache matcherCache, long divisor) {
        if (cache != null && !cache.isClosed()) {
            long current = cache.stats().weight;
            cache.trimToWeight(current / divisor);
        }
        if (matcherCache != null) {
            long current = matcherCache.weight();
            matcherCache.trimToWeight(current / divisor);
        }
    }

    private static final class TrimBinding implements ComponentCallbacks2, AutoCloseable {
        private final Context target;
        private final WeakReference<FlightCache<?, ?>> cacheRef;
        private final StateMatcherCache matcherCache;
        private final AtomicBoolean closed = new AtomicBoolean();

        TrimBinding(Context target, FlightCache<?, ?> cache, StateMatcherCache matcherCache) {
            this.target = target;
            this.cacheRef = new WeakReference<FlightCache<?, ?>>(cache);
            this.matcherCache = matcherCache;
        }

        @Override public void onTrimMemory(int level) {
            if (closed.get()) return;
            FlightCache<?, ?> cache = cacheRef.get();
            if (cache == null || cache.isClosed()) {
                close();
                applyTrimLevel(level, null, matcherCache);
                return;
            }
            applyTrimLevel(level, cache, matcherCache);
        }

        @Override public void onLowMemory() {
            if (closed.get()) return;
            FlightCache<?, ?> cache = cacheRef.get();
            if (cache == null || cache.isClosed()) {
                close();
                clearCaches(null, matcherCache);
                return;
            }
            clearCaches(cache, matcherCache);
        }

        @Override public void onConfigurationChanged(Configuration newConfig) {}

        @Override public void close() {
            if (closed.compareAndSet(false, true)) {
                target.unregisterComponentCallbacks(this);
            }
        }
    }
}
