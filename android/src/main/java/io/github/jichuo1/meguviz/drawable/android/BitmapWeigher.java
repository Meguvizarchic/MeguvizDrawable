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
 * Weighs a {@link Bitmap} by its allocation size in bytes ({@link Bitmap#getAllocationByteCount()}),
 * for a byte-capped {@link FlightCache}.
 *
 * <p>Returns {@code 0L} for an already recycled bitmap rather than throwing; {@link FlightCache}
 * itself never calls {@link Bitmap#recycle()} on eviction because an evicted bitmap may still be
 * referenced on screen. Prefer the stateless singleton {@link #INSTANCE}.</p>
 */
public final class BitmapWeigher implements FlightCache.Weigher<Bitmap> {
    /** Shared stateless singleton weigher. */
    public static final BitmapWeigher INSTANCE = new BitmapWeigher();

    private BitmapWeigher() {}

    /** Returns {@code bitmap.getAllocationByteCount()}, or {@code 0L} if already recycled. */
    @Override public long weigh(Bitmap bitmap) {
        if (bitmap == null) throw new NullPointerException("bitmap");
        if (bitmap.isRecycled()) return 0L;
        int bytes = bitmap.getAllocationByteCount();
        return bytes > 0 ? bytes : 0L;
    }
}
