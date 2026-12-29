// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.core;

/** Normalizes TL, TR, BR, BL x/y radii using one common scale. */
public final class CornerRadii {
    private CornerRadii() {}

    /** Returns a new array and never modifies the input. Width and height must be finite and nonnegative. */
    public static float[] normalize(float width, float height, float[] radii) {
        float[] result = new float[8];
        normalizeInto(width, height, radii, result);
        return result;
    }

    /**
     * Normalizes eight corner radius components into {@code out} without allocating. {@code out}
     * may alias {@code radii}; otherwise {@code radii} is never modified. Width and height must be
     * finite and nonnegative.
     */
    public static void normalizeInto(float width, float height, float[] radii, float[] out) {
        checkFinite(width);
        checkFinite(height);
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("negative bounds size");
        }
        if (radii == null || radii.length != 8) {
            throw new IllegalArgumentException("eight radius components required");
        }
        if (out == null || out.length != 8) {
            throw new IllegalArgumentException("eight output components required");
        }
        // Canonicalize -0.0f to +0.0f so scaling by 0.0 never leaks -0.0f into the output.
        float w = width == 0f ? 0f : width;
        float h = height == 0f ? 0f : height;
        for (int i = 0; i < 8; i += 2) {
            float rx = radii[i];
            float ry = radii[i + 1];
            checkFinite(rx);
            checkFinite(ry);
            if (rx <= 0f || ry <= 0f) {
                out[i] = 0f;
                out[i + 1] = 0f;
            } else {
                out[i] = rx;
                out[i + 1] = ry;
            }
        }
        if (w == 0f || h == 0f) {
            for (int i = 0; i < 8; i++) {
                out[i] = 0f;
            }
            return;
        }
        double scale = 1.0;
        scale = limit(scale, w, (double) out[0] + out[2]);
        scale = limit(scale, h, (double) out[3] + out[5]);
        scale = limit(scale, w, (double) out[4] + out[6]);
        scale = limit(scale, h, (double) out[7] + out[1]);
        if (scale < 1.0) {
            for (int i = 0; i < 8; i++) {
                out[i] = (float) (out[i] * scale);
            }
            // Float rounding can put a pair just beyond its edge. Apply the same
            // correction to every component so the geometry keeps its proportions.
            double correction = 1.0;
            correction = limit(correction, w, (double) out[0] + out[2]);
            correction = limit(correction, h, (double) out[3] + out[5]);
            correction = limit(correction, w, (double) out[4] + out[6]);
            correction = limit(correction, h, (double) out[7] + out[1]);
            if (correction < 1.0) {
                for (int i = 0; i < 8; i++) {
                    float adjusted = (float) (out[i] * correction);
                    out[i] = adjusted > 0f ? Math.nextAfter(adjusted, 0.0) : 0f;
                }
            }
            // Extreme aspect ratios (e.g. Float.MIN_VALUE paired with 1e38f) can underflow one axis
            // of a corner pair to 0 after scaling; collapse such degenerate pairs cleanly to (0, 0).
            for (int i = 0; i < 8; i += 2) {
                if (out[i] <= 0f || out[i + 1] <= 0f) {
                    out[i] = 0f;
                    out[i + 1] = 0f;
                }
            }
        }
    }

    private static double limit(double scale, float edge, double sum) {
        return sum > 0 ? Math.min(scale, edge / sum) : scale;
    }

    private static void checkFinite(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw new IllegalArgumentException("geometry must be finite");
        }
    }
}
