// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.os.Handler;
import android.os.Looper;

import io.github.jichuo1.meguviz.drawable.cache.FlightCache;

/**
 * Delivers {@link FlightCache} results on the Android main thread.
 *
 * <p>Thread-safe and stateless: all instances share a lazily initialized static {@link Handler}
 * bound to {@link Looper#getMainLooper()} (re-created only if the main looper identity changes,
 * such as across Robolectric test runs). A cache shared by several screens uses one poster; each
 * subscriber still decides on the main thread via {@link FlightCache.Subscriber#isCurrent()}
 * whether the result is wanted.</p>
 */
public final class MainThreadPoster implements FlightCache.OwnerPoster {
    private static volatile Handler shared;

    private static Handler mainHandler() {
        Looper main = Looper.getMainLooper();
        Handler current = shared;
        if (current != null && current.getLooper() == main) return current;
        Handler next = new Handler(main);
        shared = next;
        return next;
    }

    @Override public boolean post(Runnable task) {
        if (task == null) throw new NullPointerException("task");
        return mainHandler().post(task);
    }
}
