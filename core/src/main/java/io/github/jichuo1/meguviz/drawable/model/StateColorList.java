// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;

/**
 * Immutable ordered state-to-color rules. A color may contain any ARGB bits.
 *
 * <p>Rules are evaluated strictly in declaration order (first match wins); unlike AOSP
 * {@code StateListDrawable}, there is no second wildcard pass. Place an empty
 * {@code new StateSpec()} rule last if you want a catch-all entry, or rely on
 * {@link FillSpec#statefulSolid(StateColorList, int)}'s {@code fallbackColor}.</p>
 */
public final class StateColorList {
    private static final StateSpec[] NO_SPECS = new StateSpec[0];
    private static final int[] NO_COLORS = new int[0];

    private final StateSpec[] specs;
    private final int[] colors;
    /** Lazily cached {@link #hashCode()}; 0 means not computed yet (the String idiom, benign race). */
    private int hash;

    /**
     * Creates an immutable rule list defensively copying {@code specs} and {@code colors}.
     *
     * @throws NullPointerException if {@code specs}, {@code colors}, or any element of {@code specs} is null
     * @throws IllegalArgumentException if {@code specs.size() != colors.length}
     */
    public StateColorList(List<StateSpec> specs, int[] colors) {
        if (specs == null || colors == null) {
            throw new NullPointerException("specs and colors are required");
        }
        int count = specs.size();
        if (count != colors.length) {
            throw new IllegalArgumentException("each state spec needs one color");
        }
        if (count == 0) {
            this.specs = NO_SPECS;
            this.colors = NO_COLORS;
            return;
        }
        StateSpec[] copy = new StateSpec[count];
        if (specs instanceof RandomAccess) {
            for (int i = 0; i < count; i++) {
                StateSpec spec = specs.get(i);
                if (spec == null) {
                    throw new NullPointerException("state spec");
                }
                copy[i] = spec;
            }
        } else {
            int i = 0;
            for (StateSpec spec : specs) {
                if (spec == null) {
                    throw new NullPointerException("state spec");
                }
                if (i == count) {
                    throw new IllegalArgumentException("each state spec needs one color");
                }
                copy[i++] = spec;
            }
            if (i != count) {
                throw new IllegalArgumentException("each state spec needs one color");
            }
        }
        this.specs = copy;
        this.colors = colors.clone();
    }

    public int size() {
        return colors.length;
    }

    public StateSpec specAt(int index) {
        return specs[index];
    }

    public int colorAt(int index) {
        return colors[index];
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof StateColorList)) {
            return false;
        }
        StateColorList that = (StateColorList) other;
        if (hash != 0 && that.hash != 0 && hash != that.hash) return false;
        return Arrays.equals(colors, that.colors) && Arrays.equals(specs, that.specs);
    }

    @Override
    public int hashCode() {
        int cached = this.hash;
        if (cached != 0) return cached;
        // Arrays.hashCode(StateSpec[]) uses the exact same 31*h + elem.hashCode() recurrence as List.hashCode().
        int hash = 31 * Arrays.hashCode(specs) + Arrays.hashCode(colors);
        this.hash = hash;
        return hash;
    }
}
