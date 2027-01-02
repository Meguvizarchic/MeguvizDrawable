// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.spi;

import java.util.Arrays;

/** Experimental, host-free shape input. Parameters are provider-defined finite values. */
public final class ShapeRequest {
    private final float[] parameters;

    public ShapeRequest(float... parameters) {
        if (parameters == null) throw new NullPointerException("parameters");
        if (parameters.length > 32) throw new IllegalArgumentException("at most 32 parameters");
        this.parameters = parameters.clone();
        for (int i = 0; i < this.parameters.length; i++) {
            float value = this.parameters[i];
            if (Float.isNaN(value) || Float.isInfinite(value)) {
                throw new IllegalArgumentException("parameter " + i + " must be finite: " + value);
            }
            if (value == 0f) {
                this.parameters[i] = 0f;
            }
        }
    }

    public int size() { return parameters.length; }
    public float parameterAt(int index) { return parameters[index]; }
    public float[] parameters() { return parameters.clone(); }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ShapeRequest)) return false;
        return Arrays.equals(parameters, ((ShapeRequest) other).parameters);
    }

    @Override public int hashCode() {
        return Arrays.hashCode(parameters);
    }
}
