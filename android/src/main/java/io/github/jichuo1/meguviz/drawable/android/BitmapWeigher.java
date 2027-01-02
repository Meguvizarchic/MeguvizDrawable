// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Gainmap;
import android.os.Build;

import io.github.jichuo1.meguviz.drawable.cache.FlightCache;

/**
 * Weighs a {@link Bitmap} by its allocation size in bytes ({@link Bitmap#getAllocationByteCount()}),
 * plus any Ultra HDR {@link Gainmap} backing bitmap on API 34+, for a byte-capped
 * {@link FlightCache}.
 *
 * <p>Returns {@code 0L} for an already recycled bitmap rather than throwing; {@link FlightCache}
 * itself never calls {@link Bitmap#recycle()} on eviction because an evicted bitmap may still be
 * referenced on screen. Prefer the stateless singleton {@link #INSTANCE}.</p>
 */
public final class BitmapWeigher implements FlightCache.Weigher<Bitmap> {
    /** Shared stateless singleton weigher. */
    public static final BitmapWeigher INSTANCE = new BitmapWeigher();

    private BitmapWeigher() {}

    /**
     * Returns {@code bitmap.getAllocationByteCount()} (plus any API 34+ Ultra HDR gainmap bitmap
     * allocation bytes), or {@code 0L} if already recycled.
     */
    @Override public long weigh(Bitmap bitmap) {
        if (bitmap == null) throw new NullPointerException("bitmap");
        if (bitmap.isRecycled()) return 0L;
        int bytes = bitmap.getAllocationByteCount();
        long total = bytes > 0 ? bytes : 0L;
        if (Build.VERSION.SDK_INT >= 34) {
            total += Api34.gainmapBytes(bitmap);
        }
        return total;
    }

    @TargetApi(34)
    static final class Api34 {
        private Api34() {}

        static long gainmapBytes(Bitmap bitmap) {
            if (!bitmap.hasGainmap()) return 0L;
            Gainmap gainmap = bitmap.getGainmap();
            if (gainmap == null) return 0L;
            Bitmap contents = gainmap.getGainmapContents();
            if (contents == null || contents.isRecycled()) return 0L;
            int gainmapBytes = contents.getAllocationByteCount();
            return gainmapBytes > 0 ? gainmapBytes : 0L;
        }
    }
}
