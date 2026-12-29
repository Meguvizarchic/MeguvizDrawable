// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.graphics.Bitmap;

import io.github.jichuo1.meguviz.drawable.cache.FlightCache;

/**
 * Weighs a Bitmap by its allocation size in bytes, for a byte-capped {@link FlightCache}. A recycled
 * bitmap weighs 0 here only if the platform reports so; the cache never recycles anything itself.
 */
public final class BitmapWeigher implements FlightCache.Weigher<Bitmap> {
    public static final BitmapWeigher INSTANCE = new BitmapWeigher();

    private BitmapWeigher() {}

    @Override public long weigh(Bitmap bitmap) {
        if (bitmap == null) throw new NullPointerException("bitmap");
        if (bitmap.isRecycled()) return 0L;
        int bytes = bitmap.getAllocationByteCount();
        return bytes > 0 ? bytes : 0L;
    }
}
