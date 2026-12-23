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
 * Delivers {@link FlightCache} results on the main thread. A cache shared by several screens uses one
 * poster; each subscriber still decides, on the main thread, whether the result is wanted.
 */
public final class MainThreadPoster implements FlightCache.OwnerPoster {
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override public boolean post(Runnable task) {
        return handler.post(task);
    }
}
