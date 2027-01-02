// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.binding;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lifecycle, epochs and result commit for one binding owner (for example one
 * View and the slots the library fills on it). The whole object is confined to
 * the thread that created it, except that {@link RequestStamp} values may be
 * handed to workers.
 *
 * <pre>
 * CREATED --bind--&gt; BOUND &lt;--resume-- SUSPENDED
 *                    |  --suspend--&gt;  |
 *                    +------close------+--&gt; CLOSED
 * </pre>
 *
 * <p>Suspending (for example on detach) keeps every slot installed but bumps
 * the binding epoch, so results prepared before it can no longer be installed.
 * Closing is final and idempotent: it releases the resources registered with
 * {@link #own} and the slots created with {@link #slot} in reverse order,
 * without touching anything host code has since put into those slots.</p>
 *
 * <p>Preparation is orthogonal to the lifecycle. {@link #begin} issues a stamp
 * only while bound; the result may be computed anywhere, and
 * {@link #commit} later validates the stamp and installs the result in one
 * uninterrupted section on the owner thread. A result that is no longer valid
 * is released and never reaches the host. Requests are latest-wins per key: a
 * newer {@link #begin} for the same key, or a successful commit of the same
 * request, makes older stamps stale.</p>
 *
 * <p><b>Budgets &amp; safety:</b> keys must have length {@code [1, 64]}. A scope
 * allows at most 32 combined active {@link #slot} / {@link #claim} property
 * reservations and at most 64 distinct {@link #begin} request keys. Operations
 * are non-reentrant on the owner thread, and {@link #close()} promotes fatal
 * {@link Error}s above non-fatal exceptions while attaching others as
 * suppressed.</p>
 */
public final class BindingScope implements AutoCloseable {
    public enum State { CREATED, BOUND, SUSPENDED, CLOSED }

    /** Outcome of {@link #commit}; every outcome except COMMITTED released the result. */
    public enum CommitOutcome {
        COMMITTED,
        /** Superseded, consumed, or prepared under another epoch or environment. */
        STALE,
        /** The scope is suspended. */
        NOT_BOUND,
        CLOSED,
        /** The stamp was issued by a different scope. */
        FOREIGN,
        /** The result was valid but the installer declined it, e.g. the host took the slot over. */
        REJECTED
    }

    /** Something to release when the scope closes, e.g. a callback registration. */
    public interface Releasable {
        void release();
    }

    /**
     * Installs a valid result. Returns true if it took ownership of the result,
     * false to decline it (which releases it). It may also throw, which
     * releases the result and propagates.
     */
    public interface Installer<R> {
        boolean install(R result);
    }

    private static final int MAX_KEYS = 64;
    private static final int MAX_SLOTS = 32;
    private static final int MAX_KEY_LENGTH = 64;
    private static final AtomicLong NEXT_SCOPE_ID = new AtomicLong(1);

    private static final class KeyState {
        long latest;
        boolean consumed;
    }

    private static final class ResourceNode {
        Releasable releasable;
        ResourceNode prev;
        ResourceNode next;
        boolean removed;

        ResourceNode(Releasable releasable) {
            this.releasable = releasable;
        }
    }

    private final Thread owner = Thread.currentThread();
    private final long scopeId = NEXT_SCOPE_ID.getAndIncrement();
    private final long ownerEpoch;
    private long environmentVersion;
    private Map<String, KeyState> requests;
    private Set<String> claimedKeys;
    private ResourceNode resourceHead;
    private ResourceNode resourceTail;
    private State state = State.CREATED;
    private BindingEnvironment environment;
    private RequestStamp.EpochSnapshot currentSnapshot;
    private long bindingEpoch;
    private long nextRequestId = 1;
    private boolean busy;

    /** @param ownerEpoch host-chosen generation of the owner this scope serves; stamps carry it */
    public BindingScope(long ownerEpoch) {
        if (ownerEpoch < 0) throw new IllegalArgumentException("negative ownerEpoch");
        this.ownerEpoch = ownerEpoch;
    }

    public long ownerEpoch() { return ownerEpoch; }

    public State state() {
        checkThread();
        return state;
    }

    /** Incremented by every suspension; 0 before the first bind. */
    public long bindingEpoch() {
        checkThread();
        return bindingEpoch;
    }

    /** The current environment while bound or suspended, otherwise null. */
    public BindingEnvironment environment() {
        checkThread();
        return environment;
    }

    /** CREATED to BOUND, after the host has installed state and metrics. Allowed once. */
    public void bind(BindingEnvironment initial) {
        if (initial == null) throw new NullPointerException("environment");
        enter();
        try {
            if (state != State.CREATED) throw new IllegalStateException("already bound or closed: " + state);
            environment = initial;
            environmentVersion = 1;
            bindingEpoch = 1;
            currentSnapshot = new RequestStamp.EpochSnapshot(
                    scopeId, ownerEpoch, bindingEpoch, environmentVersion, environment);
            state = State.BOUND;
        } finally {
            busy = false;
        }
    }

    /** BOUND to SUSPENDED and invalidates in-flight results. Returns false if already suspended or closed. */
    public boolean suspend() {
        checkThread();
        if (state == State.CLOSED) return false;
        enter();
        try {
            if (state == State.CREATED) throw new IllegalStateException("scope is not bound");
            if (state != State.BOUND) return false;
            state = State.SUSPENDED;
            bindingEpoch++;
            currentSnapshot = null;
            return true;
        } finally {
            busy = false;
        }
    }

    /** SUSPENDED to BOUND with the environment valid at reconnect. Returns false if not suspended. */
    public boolean resume(BindingEnvironment current) {
        if (current == null) throw new NullPointerException("environment");
        checkThread();
        if (state == State.CLOSED) return false;
        enter();
        try {
            if (state == State.CREATED) throw new IllegalStateException("scope is not bound");
            if (state != State.SUSPENDED) return false;
            environment = current;
            environmentVersion++;
            currentSnapshot = new RequestStamp.EpochSnapshot(
                    scopeId, ownerEpoch, bindingEpoch, environmentVersion, environment);
            state = State.BOUND;
            return true;
        } finally {
            busy = false;
        }
    }

    /**
     * Records a changed environment while bound; older stamps become stale.
     * Returns false if nothing changed or the scope is closed.
     */
    public boolean updateEnvironment(BindingEnvironment current) {
        if (current == null) throw new NullPointerException("environment");
        checkThread();
        if (state == State.CLOSED) return false;
        enter();
        try {
            if (state != State.BOUND) throw new IllegalStateException("update requires a bound scope; resume instead");
            if (current.equals(environment)) return false;
            environment = current;
            environmentVersion++;
            currentSnapshot = new RequestStamp.EpochSnapshot(
                    scopeId, ownerEpoch, bindingEpoch, environmentVersion, environment);
            return true;
        } finally {
            busy = false;
        }
    }

    /** Takes ownership of a resource, released at close in reverse registration order. */
    public <T extends Releasable> T own(T resource) {
        if (resource == null) throw new NullPointerException("resource");
        enter();
        try {
            if (state == State.CLOSED) throw new IllegalStateException("scope is closed");
            appendResource(resource);
            return resource;
        } finally {
            busy = false;
        }
    }

    /**
     * Creates a binding for one host property whose claim is tied to this
     * scope: its owner token is the scope and it is closed with it. Closing the
     * returned binding early releases the key reservation immediately.
     */
    public <T> SlotBinding<T> slot(String key, SlotBinding.Slot<T> slot, SlotBinding.Releaser<T> releaser) {
        requireKey(key);
        if (slot == null) throw new NullPointerException("slot");
        enter();
        try {
            if (state == State.CLOSED) throw new IllegalStateException("scope is closed");
            reserveKey(key);
            final SlotBinding<T> binding = new SlotBinding<T>(slot, this, releaser);
            final SlotResource resource = new SlotResource(key, binding);
            resource.node = appendResource(resource);
            binding.setCloseHook(resource);
            return binding;
        } finally {
            busy = false;
        }
    }

    /**
     * Reserves a property key for an owner that manages the host property itself, for example a
     * library that installs its own drawable. The key is exclusive with {@link #slot} and other
     * claims in this scope until the claim is closed or the scope closes, so two owners cannot both
     * believe they own the same property. Closing the claim does not touch the host property.
     */
    public Claim claim(String key) {
        requireKey(key);
        enter();
        try {
            if (state == State.CLOSED) throw new IllegalStateException("scope is closed");
            reserveKey(key);
            final Claim claim = new Claim(key);
            claim.node = appendResource(new Releasable() {
                @Override public void release() { claim.releaseFromScope(); }
            });
            return claim;
        } finally {
            busy = false;
        }
    }

    /** An exclusive reservation made by {@link #claim}. Owner-thread only; closing is idempotent. */
    public final class Claim implements AutoCloseable {
        private final String key;
        private ResourceNode node;
        private boolean released;

        private Claim(String key) { this.key = key; }

        public String key() { return key; }

        public boolean isReleased() {
            checkThread();
            return released;
        }

        @Override public void close() {
            checkThread();
            if (released) return;
            if (state == State.CLOSED) {
                // Re-entered from a Releasable during BindingScope.close(): release idempotently
                // without tripping the busy guard.
                releaseFromScope();
                return;
            }
            enter();
            try {
                releaseFromScope();
            } finally {
                busy = false;
            }
        }

        private void releaseFromScope() {
            if (released) return;
            released = true;
            if (claimedKeys != null) {
                claimedKeys.remove(key);
            }
            ResourceNode current = node;
            if (current != null) {
                node = null;
                if (state == State.CLOSED) {
                    // BindingScope.close() may still be walking current.prev in reverse order;
                    // mark removed and drop releasable without severing the prev link.
                    current.removed = true;
                    current.releasable = null;
                } else {
                    unlinkResource(current);
                }
            }
        }
    }

    private final class SlotResource implements Releasable, Runnable {
        private final String key;
        private final SlotBinding<?> binding;
        private ResourceNode node;
        private boolean released;

        SlotResource(String key, SlotBinding<?> binding) {
            this.key = key;
            this.binding = binding;
        }

        @Override public void release() {
            try {
                binding.close();
            } finally {
                releaseFromScope();
            }
        }

        @Override public void run() {
            checkThread();
            if (released) return;
            if (state == State.CLOSED) {
                releaseFromScope();
                return;
            }
            enter();
            try {
                releaseFromScope();
            } finally {
                busy = false;
            }
        }

        private void releaseFromScope() {
            if (released) return;
            released = true;
            if (claimedKeys != null) {
                claimedKeys.remove(key);
            }
            ResourceNode current = node;
            if (current != null) {
                node = null;
                if (state == State.CLOSED) {
                    current.removed = true;
                    current.releasable = null;
                } else {
                    unlinkResource(current);
                }
            }
        }
    }

    private ResourceNode appendResource(Releasable resource) {
        ResourceNode node = new ResourceNode(resource);
        if (resourceTail == null) {
            resourceHead = node;
            resourceTail = node;
        } else {
            node.prev = resourceTail;
            resourceTail.next = node;
            resourceTail = node;
        }
        return node;
    }

    private void unlinkResource(ResourceNode node) {
        if (node.removed) return;
        node.removed = true;
        ResourceNode prev = node.prev;
        ResourceNode next = node.next;
        if (prev != null) prev.next = next;
        else if (resourceHead == node) resourceHead = next;
        if (next != null) next.prev = prev;
        else if (resourceTail == node) resourceTail = prev;
        node.prev = null;
        node.next = null;
        node.releasable = null;
    }

    private void reserveKey(String key) {
        if (claimedKeys == null) {
            claimedKeys = new HashSet<String>(4);
        } else {
            if (claimedKeys.contains(key)) throw new IllegalArgumentException("key already claimed: " + key);
            if (claimedKeys.size() >= MAX_SLOTS) throw new IllegalStateException("property budget exceeded");
        }
        claimedKeys.add(key);
    }

    /** Issues a stamp for the latest request of key; requires BOUND. */
    public RequestStamp begin(String key) {
        requireKey(key);
        enter();
        try {
            if (state != State.BOUND) throw new IllegalStateException("requests require a bound scope: " + state);
            if (requests == null) {
                requests = new HashMap<String, KeyState>(4);
            }
            KeyState entry = requests.get(key);
            if (entry == null) {
                if (requests.size() >= MAX_KEYS) throw new IllegalStateException("request key budget exceeded");
                entry = new KeyState();
                requests.put(key, entry);
            }
            long id = nextRequestId++;
            entry.latest = id;
            entry.consumed = false;
            return new RequestStamp(currentSnapshot, key, id);
        } finally {
            busy = false;
        }
    }

    /**
     * Validates stamp and installs result in one section on the owner thread.
     * Nothing may suspend or queue between the check and the installation; the
     * installer must not call back into this scope. A result that is not
     * installed (stale, declined by the installer, or the installer threw) is
     * passed to releaser after the section has ended, so the releaser may use
     * the scope. Called from the wrong thread this throws without releasing:
     * post to the owner first.
     */
    public <R> CommitOutcome commit(RequestStamp stamp, R result, Installer<R> installer,
            SlotBinding.Releaser<R> releaser) {
        if (stamp == null) throw new NullPointerException("stamp");
        if (result == null) throw new NullPointerException("result");
        if (installer == null) throw new NullPointerException("installer");
        if (releaser == null) throw new NullPointerException("releaser");
        enter();
        CommitOutcome outcome;
        Throwable failure = null;
        try {
            KeyState entry = null;
            RequestStamp.EpochSnapshot active = currentSnapshot;
            if (active != null && stamp.snapshot() == active) {
                entry = requests == null ? null : requests.get(stamp.key());
                outcome = (entry == null || entry.consumed || entry.latest != stamp.requestId())
                        ? CommitOutcome.STALE : CommitOutcome.COMMITTED;
            } else if (stamp.scopeId() != scopeId) {
                outcome = CommitOutcome.FOREIGN;
            } else if (state == State.CLOSED) {
                outcome = CommitOutcome.CLOSED;
            } else if (state != State.BOUND) {
                outcome = CommitOutcome.NOT_BOUND;
            } else {
                outcome = CommitOutcome.STALE;
            }
            if (outcome == CommitOutcome.COMMITTED) {
                entry.consumed = true;
                try {
                    if (!installer.install(result)) outcome = CommitOutcome.REJECTED;
                } catch (RuntimeException e) {
                    failure = e;
                } catch (Error e) {
                    failure = e;
                }
            }
        } finally {
            busy = false;
        }
        if (failure != null) {
            Throwable combined = releaseAfterFailure(releaser, result, failure);
            if (combined instanceof RuntimeException) throw (RuntimeException) combined;
            throw (Error) combined;
        }
        if (outcome != CommitOutcome.COMMITTED) releaser.release(result);
        return outcome;
    }

    /**
     * Idempotent. Releases all owned resources, each exactly once, even if some
     * fail; the first failure is rethrown with the others suppressed.
     */
    @Override public void close() {
        checkThread();
        if (state == State.CLOSED) return;
        enter();
        try {
            state = State.CLOSED;
            environment = null;
            currentSnapshot = null;
            if (requests != null) requests.clear();
            ResourceNode cursor = resourceTail;
            resourceHead = null;
            resourceTail = null;
            Throwable failure = null;
            while (cursor != null) {
                ResourceNode prev = cursor.prev;
                cursor.prev = null;
                cursor.next = null;
                if (!cursor.removed) {
                    cursor.removed = true;
                    Releasable target = cursor.releasable;
                    cursor.releasable = null;
                    if (target != null) {
                        try {
                            target.release();
                        } catch (RuntimeException e) {
                            failure = accumulate(failure, e);
                        } catch (Error e) {
                            failure = accumulate(failure, e);
                        }
                    }
                }
                cursor = prev;
            }
            if (claimedKeys != null) claimedKeys.clear();
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
        } finally {
            busy = false;
        }
    }

    private static <R> Throwable releaseAfterFailure(SlotBinding.Releaser<R> releaser, R result, Throwable failure) {
        try {
            releaser.release(result);
            return failure;
        } catch (RuntimeException secondary) {
            return accumulate(failure, secondary);
        } catch (Error secondary) {
            return accumulate(failure, secondary);
        }
    }

    private static boolean isFatal(Throwable error) {
        return error instanceof VirtualMachineError
                || error instanceof ThreadDeath
                || error instanceof LinkageError;
    }

    static Throwable accumulate(Throwable first, Throwable next) {
        if (first == null) return next;
        if (first == next) return first;
        if ((!(first instanceof Error) && next instanceof Error)
                || (!isFatal(first) && isFatal(next))) {
            next.addSuppressed(first);
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    private static void requireKey(String key) {
        if (key == null) throw new NullPointerException("key");
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("key length must be in [1,64]");
        }
    }

    private void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong owner thread");
    }

    private void enter() {
        checkThread();
        if (busy) throw new IllegalStateException("Reentrant scope operation");
        busy = true;
    }

    @Override public String toString() {
        return "BindingScope{state=" + state + ", ownerEpoch=" + ownerEpoch + ", bindingEpoch=" + bindingEpoch + '}';
    }
}
