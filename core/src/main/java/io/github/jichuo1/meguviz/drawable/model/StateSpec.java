// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.model;

import java.util.Arrays;

/**
 * An immutable ordered state specification using positive and negative state attribute IDs.
 *
 * <p>Positive values require the state ID to be present, negative values require its absolute value
 * to be absent, and {@code 0} terminates matching early (an empty spec matches every state).
 * {@link Integer#MIN_VALUE} is rejected because its negation overflows. Note that any trailing
 * elements after a {@code 0} terminator are ignored during matching but still participate in
 * {@link #equals(Object)} and {@link #hashCode()}.</p>
 */
public final class StateSpec {
    private final int[] conditions;
    /** Lazily cached {@link #hashCode()}; 0 means not computed yet (the String idiom, benign race). */
    private int hash;

    /**
     * Creates an immutable specification defensively copying {@code conditions}.
     *
     * @throws NullPointerException if {@code conditions} is null
     * @throws IllegalArgumentException if any condition before the first {@code 0} is {@link Integer#MIN_VALUE}
     */
    public StateSpec(int... conditions) {
        if (conditions == null) {
            throw new NullPointerException("conditions");
        }
        this.conditions = conditions.clone();
        for (int condition : this.conditions) {
            if (condition == 0) {
                break;
            }
            if (condition == Integer.MIN_VALUE) {
                throw new IllegalArgumentException("state ID cannot be represented as a positive int");
            }
        }
    }

    /** Returns a defensive copy, including any values following the zero terminator. */
    public int[] conditions() {
        return conditions.clone();
    }

    public int size() {
        return conditions.length;
    }

    public int conditionAt(int index) {
        return conditions[index];
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof StateSpec)) return false;
        StateSpec that = (StateSpec) other;
        if (hash != 0 && that.hash != 0 && hash != that.hash) return false;
        return Arrays.equals(conditions, that.conditions);
    }

    @Override
    public int hashCode() {
        int cached = this.hash;
        if (cached != 0) return cached;
        int hash = Arrays.hashCode(conditions);
        this.hash = hash;
        return hash;
    }
}
