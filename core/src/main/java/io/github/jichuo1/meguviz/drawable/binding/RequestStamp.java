// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.binding;

/**
 * Immutable, host-free identity of one preparation request. It is safe to hand
 * to a worker thread; only {@link BindingScope#commit} can turn a result
 * computed under it into an installation.
 */
public final class RequestStamp {
    /**
     * Immutable, host-free epoch state shared across all stamps issued within one bound epoch of
     * a {@link BindingScope}, halving per-request stamp allocation (64 B -> 32 B) and enabling
     * single-reference epoch comparison in {@link BindingScope#commit}.
     */
    static final class EpochSnapshot {
        final long scopeId;
        final long ownerEpoch;
        final long bindingEpoch;
        final long environmentVersion;
        final BindingEnvironment environment;

        EpochSnapshot(long scopeId, long ownerEpoch, long bindingEpoch,
                long environmentVersion, BindingEnvironment environment) {
            this.scopeId = scopeId;
            this.ownerEpoch = ownerEpoch;
            this.bindingEpoch = bindingEpoch;
            this.environmentVersion = environmentVersion;
            this.environment = environment;
        }
    }

    private final EpochSnapshot snapshot;
    private final String key;
    private final long requestId;

    RequestStamp(EpochSnapshot snapshot, String key, long requestId) {
        this.snapshot = snapshot;
        this.key = key;
        this.requestId = requestId;
    }

    EpochSnapshot snapshot() { return snapshot; }
    long scopeId() { return snapshot.scopeId; }
    public String key() { return key; }
    public long requestId() { return requestId; }
    public long ownerEpoch() { return snapshot.ownerEpoch; }
    public long bindingEpoch() { return snapshot.bindingEpoch; }
    /** Counts every environment change, so a change and its reversal still invalidate. */
    long environmentVersion() { return snapshot.environmentVersion; }
    public BindingEnvironment environment() { return snapshot.environment; }

    @Override public String toString() {
        return "RequestStamp{key=" + key + ", request=" + requestId + ", ownerEpoch=" + snapshot.ownerEpoch
                + ", bindingEpoch=" + snapshot.bindingEpoch + ", " + snapshot.environment + '}';
    }
}
