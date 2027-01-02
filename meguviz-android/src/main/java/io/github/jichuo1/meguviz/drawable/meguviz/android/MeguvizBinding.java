// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.meguviz.android;

import io.github.jichuo1.meguviz.android.runtime.core.BindingLease;
import io.github.jichuo1.meguviz.android.runtime.core.BoundedMailbox;
import io.github.jichuo1.meguviz.android.runtime.core.EpochDomain;
import io.github.jichuo1.meguviz.android.runtime.core.LifecycleScope;
import io.github.jichuo1.meguviz.android.runtime.core.OwnerDispatcher;
import io.github.jichuo1.meguviz.android.runtime.core.Registration;
import io.github.jichuo1.meguviz.android.runtime.core.WorkToken;
import io.github.jichuo1.meguviz.android.runtime.resources.ResourceSnapshot;
import io.github.jichuo1.meguviz.android.runtime.resources.ResourceState;
import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.binding.RequestStamp;
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * Connects one drawable {@link BindingScope} to the three MeguvizAndroid authorities that already
 * decide when work may run: the {@link LifecycleScope} (attached, started, visible, rebind), the
 * {@link ResourceState} (configuration and theme epochs) and, optionally, a {@link BoundedMailbox}
 * driven by the shared {@code FrameScheduler}. The bridge adds no thread, handler or frame
 * callback of its own and copies no MeguvizAndroid state: it projects it.
 *
 * <p><b>Projection.</b> {@link #project()} turns the resource and theme epochs plus a caller supplied
 * registry revision into the {@link BindingEnvironment} of the drawable scope. The sum of the two
 * epochs only ever grows, so any invalidation changes it.</p>
 *
 * <p><b>Two gates.</b> A {@link Request} carries the drawable scope's stamp and a MeguvizAndroid
 * {@link WorkToken} backed by a same-epoch {@link BindingLease}. A result installs only if both
 * agree: the token must still be current (attach, rebind and resource epochs) and the lifecycle
 * active, and the drawable scope must accept the stamp. Everything else is released, never
 * installed.</p>
 *
 * <p><b>Fast paths &amp; reuse.</b> Reuse a single {@code MeguvizBinding} instance across updates
 * rather than recreating one per frame: all {@link #begin} calls within the same attach/rebind/
 * resource/theme epoch share one {@link BindingLease} and {@link WorkToken} (rotating only when an
 * epoch advances), {@link #project()} reuses the immutable {@link BindingEnvironment}, and
 * {@link #post} reuses an ABA-free two-slot pool of work wrappers. Use the 2-argument
 * {@link #create(LifecycleScope, ResourceState)} when committing only on the owner thread, the
 * 3-argument {@link #create(LifecycleScope, ResourceState, BoundedMailbox)} when posting through a
 * {@link BoundedMailbox} without a custom provider registry, or the 5-argument
 * {@link #create(LifecycleScope, ResourceState, BoundedMailbox, RegistrySource, long)} when also
 * supplying a {@link RegistrySource} and {@code ownerEpoch}.</p>
 *
 * <p><b>Lifecycle.</b> The bridge cannot observe lifecycle transitions, so {@link #sync()} aligns the
 * drawable scope with the lifecycle on demand: it is called by {@link #begin} and the commit paths
 * and may be called by hosts after they change the lifecycle. An inactive lifecycle suspends the
 * scope (slots stay installed); closing the lifecycle closes the bridge and its scope. Never store
 * a {@code MeguvizBinding} (or its slots) as a value in a {@code WeakHashMap<View, ...>}.</p>
 *
 * <p>All methods except {@link #post} must run on the lifecycle's owner thread.</p>
 */
public final class MeguvizBinding implements AutoCloseable {
    /** Supplies the revision of the host's provider registry; it must change when the registry does. */
    public interface RegistrySource {
        long revision();
    }

    /** Outcome of an update. Every outcome except {@link #COMMITTED} released the result. */
    public enum UpdateResult {
        COMMITTED,
        /** Superseded, or prepared before an attach, rebind, resource or registry change. */
        STALE,
        /** The lifecycle is not active (detached, stopped or hidden). */
        INACTIVE,
        /** The installer declined the result, for example because the host took the slot over. */
        REJECTED,
        CLOSED
    }

    /** Receives the outcome of a posted update on the owner thread. */
    public interface Listener {
        void onResult(UpdateResult result);

        /** The installer or releaser threw; the result is released. */
        void onFailure(Throwable failure);
    }

    /** One preparation request. Single use; hand it to exactly one commit or post. */
    public static final class Request {
        private static final AtomicIntegerFieldUpdater<Request> USED =
                AtomicIntegerFieldUpdater.newUpdater(Request.class, "used");
        private final MeguvizBinding owner;
        private final RequestStamp stamp;
        private final WorkToken token;
        private final BoundedMailbox.Slot slot;
        @SuppressWarnings("unused")
        private volatile int used;

        private Request(MeguvizBinding owner, RequestStamp stamp, WorkToken token, BoundedMailbox.Slot slot) {
            this.owner = owner;
            this.stamp = stamp;
            this.token = token;
            this.slot = slot;
        }

        /** The stamp for workers; it holds no Android object. */
        public RequestStamp stamp() { return stamp; }
    }

    /** Result of {@link #post}. */
    public static final class Posting {
        private final BoundedMailbox.Admission admission;
        private final BoundedMailbox.WorkHandle handle;

        private Posting(BoundedMailbox.Admission admission, BoundedMailbox.WorkHandle handle) {
            this.admission = admission;
            this.handle = handle;
        }

        public BoundedMailbox.Admission admission() { return admission; }

        /** Null unless the mailbox accepted the update. */
        public BoundedMailbox.WorkHandle handle() { return handle; }

        public boolean accepted() { return handle != null; }
    }

    private static final int MAX_SLOTS = 64;
    private static final int MAX_KEY_LENGTH = 64;
    private static final Posting REJECTED_CAPACITY = new Posting(BoundedMailbox.Admission.REJECTED_CAPACITY, null);
    private static final Posting REJECTED_CLOSED = new Posting(BoundedMailbox.Admission.REJECTED_CLOSED, null);
    private static final Posting UNSUPPORTED = new Posting(BoundedMailbox.Admission.UNSUPPORTED, null);
    @SuppressWarnings("rawtypes")
    private static final AtomicReferenceFieldUpdater<MeguvizBinding, PostedWork> WORK_SLOT_0 =
            AtomicReferenceFieldUpdater.newUpdater(MeguvizBinding.class, PostedWork.class, "workSlot0");
    @SuppressWarnings("rawtypes")
    private static final AtomicReferenceFieldUpdater<MeguvizBinding, PostedWork> WORK_SLOT_1 =
            AtomicReferenceFieldUpdater.newUpdater(MeguvizBinding.class, PostedWork.class, "workSlot1");

    private final LifecycleScope lifecycle;
    private final ResourceState resources;
    private final BoundedMailbox mailbox;
    private final RegistrySource registry;
    private final OwnerDispatcher dispatcher;
    private final BindingScope scope;
    private final Registration registration;
    private final Map<String, BoundedMailbox.Slot> slots = new HashMap<String, BoundedMailbox.Slot>();
    /**
     * The resource and theme domains of {@link #resources}, captured once. {@code ResourceState}
     * holds them in final fields, so the array contents never change; {@link BindingLease} clones
     * the array it is given, so sharing this one is safe.
     */
    private final EpochDomain[] allDependencies;
    /** Last stamp observed for each domain of {@link #allDependencies}; null until first read. */
    private final EpochDomain.Stamp[] dependencyStamps;
    /** Reusable lease shared by all requests issued in the same attach/rebind/resource/theme epoch. */
    private BindingLease sharedLease;
    private long projectedResourceRevision;
    private long projectedRegistryRevision;
    private BindingEnvironment projectedEnvironment;
    private volatile boolean closed;
    /** Two-slot ABA-free lock-free pool of PostedWork+ReleaseWork pairs; cleared on close(). */
    @SuppressWarnings("unused")
    private volatile PostedWork<?> workSlot0;
    @SuppressWarnings("unused")
    private volatile PostedWork<?> workSlot1;

    private MeguvizBinding(LifecycleScope lifecycle, ResourceState resources, BoundedMailbox mailbox,
            RegistrySource registry, long ownerEpoch) {
        this.lifecycle = lifecycle;
        this.resources = resources;
        this.mailbox = mailbox;
        this.registry = registry;
        this.dispatcher = lifecycle.dispatcher();
        dispatcher.checkOwner();
        if (mailbox != null) {
            // BoundedMailbox 1.2.0 exposes no public scope()/dispatcher() getter; probing newSlot()
            // is side-effect-free and verifies the mailbox shares this owner thread and is open.
            mailbox.newSlot();
        }
        allDependencies = resources.dependencies(ResourceState.ALL);
        dependencyStamps = new EpochDomain.Stamp[allDependencies.length];
        scope = new BindingScope(ownerEpoch);
        scope.bind(project());
        registration = lifecycle.own(new Registration(dispatcher, new Runnable() {
            @Override public void run() { close(); }
        }));
    }

    /** The registry of a host without providers: its revision never changes. */
    private static final RegistrySource NO_REGISTRY = new RegistrySource() {
        @Override public long revision() { return 0L; }
    };

    /**
     * The short form for a host that only commits on the owner thread and registers no providers:
     * exactly {@code create(lifecycle, resources, null, registry, 0)} with a registry whose revision is
     * always 0. There is no mailbox, so {@link #post} is refused; attach, rebind and resource changes
     * still invalidate requests, because those come from {@code lifecycle} and {@code resources}.
     * With a MeguvizAndroid {@code ViewScope} this is
     * {@code MeguvizBinding.create(scope.lifecycle(), scope.resources().state())}.
     */
    public static MeguvizBinding create(LifecycleScope lifecycle, ResourceState resources) {
        return create(lifecycle, resources, null, NO_REGISTRY, 0L);
    }

    /**
     * Convenience factory for a host that posts background updates through {@code mailbox} and
     * registers no shape providers: equivalent to
     * {@code create(lifecycle, resources, mailbox, NO_REGISTRY, 0L)}.
     *
     * @param mailbox optional; required only for {@link #post}. It must belong to {@code lifecycle}
     *        and be driven by the application's single frame scheduler.
     */
    public static MeguvizBinding create(LifecycleScope lifecycle, ResourceState resources,
            BoundedMailbox mailbox) {
        return create(lifecycle, resources, mailbox, NO_REGISTRY, 0L);
    }

    /**
     * @param mailbox optional; required only for {@link #post}. It must belong to {@code lifecycle}
     *        and be driven by the application's single frame scheduler.
     * @param ownerEpoch host generation of the owner; stamped into every request
     */
    public static MeguvizBinding create(LifecycleScope lifecycle, ResourceState resources, BoundedMailbox mailbox,
            RegistrySource registry, long ownerEpoch) {
        Objects.requireNonNull(lifecycle, "lifecycle");
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(registry, "registry");
        MeguvizBinding binding = new MeguvizBinding(lifecycle, resources, mailbox, registry, ownerEpoch);
        binding.sync();
        return binding;
    }

    /** The drawable scope; create slots with {@link BindingScope#slot} and own resources through it. */
    public BindingScope scope() { return scope; }

    /**
     * The current environment: resource plus theme epochs and the registry revision.
     *
     * <p>The domains are final and their stamps are immutable, so a stamp is re-read only when
     * {@link EpochDomain#matches} reports a change. An unchanged projection returns the same
     * immutable {@link BindingEnvironment} instance instead of allocating a new one; a caller that
     * keeps the old instance still holds a valid snapshot, and {@link BindingScope} compares by
     * value. This keeps the per-request path (begin/commit/sync) free of the array, stamp and
     * environment allocations the uncached projection would make.</p>
     */
    public BindingEnvironment project() {
        dispatcher.checkOwner();
        return projectEnvironment(currentResourceRevision());
    }

    private long currentResourceRevision() {
        EpochDomain[] domains = allDependencies;
        EpochDomain.Stamp[] stamps = dependencyStamps;
        long resourceRevision = 0;
        for (int i = 0; i < domains.length; i++) {
            EpochDomain domain = domains[i];
            EpochDomain.Stamp stamp = stamps[i];
            if (!domain.matches(stamp)) {
                stamp = domain.stamp();
                stamps[i] = stamp;
            }
            resourceRevision += stamp.epoch();
        }
        return resourceRevision & Long.MAX_VALUE;
    }

    private BindingEnvironment projectEnvironment(long resourceRevision) {
        long registryRevision = registry.revision();
        if (registryRevision < 0L) {
            throw new IllegalArgumentException(
                    "registry.revision() must be non-negative, got " + registryRevision);
        }
        BindingEnvironment cached = projectedEnvironment;
        if (cached != null && resourceRevision == projectedResourceRevision
                && registryRevision == projectedRegistryRevision) {
            return cached;
        }
        BindingEnvironment environment = new BindingEnvironment(resourceRevision, registryRevision);
        projectedResourceRevision = resourceRevision;
        projectedRegistryRevision = registryRevision;
        projectedEnvironment = environment;
        return environment;
    }

    /** The density the authoritative snapshot describes, in the unit {@code RecipeDrawable} expects. */
    public float density() {
        dispatcher.checkOwner();
        ResourceSnapshot snapshot = resources.snapshot();
        int dpi = snapshot.densityDpi;
        return dpi > 0 ? dpi / 160f : 1f;
    }

    /** True while the lifecycle is active and the drawable scope accepts new requests. */
    public boolean isActive() {
        sync();
        return !closed && scope.state() == BindingScope.State.BOUND;
    }

    /**
     * Aligns the drawable scope with the lifecycle and the projected environment. Returns true if
     * anything changed (suspend, resume, environment update or close).
     */
    public boolean sync() {
        dispatcher.checkOwner();
        if (closed) return false;
        if (lifecycle.admissionClosed() || lifecycle.isClosed()) {
            close();
            return true;
        }
        long resourceRevision;
        try {
            resourceRevision = currentResourceRevision();
        } catch (IllegalStateException resourcesClosed) {
            // Only closed resource/theme EpochDomains close the binding; a host IllegalStateException
            // thrown by registry.revision() must propagate without tearing down the binding.
            close();
            return true;
        }
        BindingEnvironment environment = projectEnvironment(resourceRevision);
        if (lifecycle.isActive()) {
            if (scope.state() == BindingScope.State.SUSPENDED) return scope.resume(environment);
            return scope.updateEnvironment(environment);
        }
        return scope.suspend();
    }

    /**
     * Starts a request for the latest update of {@code key}. Requires an active lifecycle.
     * A newer request for the same key makes older ones stale.
     */
    public Request begin(String key) {
        dispatcher.checkOwner();
        sync();
        requireOpen();
        if (key == null) throw new NullPointerException("key");
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "key length must be in [1," + MAX_KEY_LENGTH + "], got " + key.length());
        }
        if (scope.state() != BindingScope.State.BOUND) {
            throw new IllegalStateException(
                    "begin(\"" + key + "\") requires a bound scope, but scope state is " + scope.state());
        }
        // Acquire the mailbox slot and current-epoch token before advancing the drawable scope so a
        // closed/over-budget mailbox never supersedes an in-flight request in scope, and commit a
        // newly allocated slot to `slots` only after scope.begin(key) succeeds.
        BoundedMailbox.Slot slot = null;
        boolean newlyAllocatedSlot = false;
        if (mailbox != null) {
            slot = slots.get(key);
            if (slot == null) {
                if (slots.size() >= MAX_SLOTS) {
                    throw new IllegalStateException(
                            "mailbox slot budget exceeded for key \"" + key + "\" (max " + MAX_SLOTS + " keys)");
                }
                slot = mailbox.newSlot();
                newlyAllocatedSlot = true;
            }
        }
        WorkToken token = currentToken();
        RequestStamp stamp = scope.begin(key);
        if (newlyAllocatedSlot) {
            slots.put(key, slot);
        }
        return new Request(this, stamp, token, slot);
    }

    /**
     * Installs {@code result} now, on the owner thread. The result is released unless installed.
     * An installer or releaser exception is rethrown after the result was released; unlike
     * {@link LifecycleScope#commit} it does not close the lifecycle.
     */
    public <R> UpdateResult commit(Request request, R result, BindingScope.Installer<R> installer,
            SlotBinding.Releaser<R> releaser) {
        dispatcher.checkOwner();
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(installer, "installer");
        Objects.requireNonNull(releaser, "releaser");
        claim(request);
        if (closed || syncReleasingOnFailure(result, releaser)) {
            releaser.release(result);
            return UpdateResult.CLOSED;
        }
        // Check the exact same two gates as LifecycleScope.commit() directly, avoiding the
        // per-call closure/array wrappers previously needed to stop LifecycleScope from closing
        // on an installer failure.
        if (!lifecycle.isCurrent(request.token)) {
            releaser.release(result);
            return UpdateResult.STALE;
        }
        if (!lifecycle.isActive()) {
            releaser.release(result);
            return UpdateResult.INACTIVE;
        }
        return installUnderGate(request, result, installer, releaser);
    }

    /**
     * Hands a result computed on any thread to the mailbox, which installs it on the owner thread in
     * a frame, or never. At most one update per key waits: a newer post replaces an older one.
     *
     * <p>The releaser also runs when the update is replaced, rejected or dropped, which can happen on
     * the posting thread, so it must be safe to call from any thread. An installer failure goes to
     * {@code listener} if there is one; without a listener it propagates into the mailbox, which
     * treats it as fatal.</p>
     */
    public <R> Posting post(Request request, final R result, final BindingScope.Installer<R> installer,
            final SlotBinding.Releaser<R> releaser, final Listener listener) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(installer, "installer");
        Objects.requireNonNull(releaser, "releaser");
        if (mailbox == null) throw new IllegalStateException("created without a mailbox");
        claim(request);
        PostedWork<R> work = acquireWork(request, result, installer, releaser, listener);
        BoundedMailbox.Submission submission = mailbox.offerState(
                request.slot, request.token, work, work.releaseTask);
        if (!submission.accepted()) {
            work.releaseAndRecycle();
            return rejectedPosting(submission.admission());
        }
        // Once accepted, work belongs exclusively to the mailbox and may already have been
        // executed and recycled on the owner thread; never touch work again here.
        return new Posting(submission.admission(), submission.handle());
    }

    @Override public void close() {
        dispatcher.checkOwner();
        if (closed) return;
        closed = true;
        WORK_SLOT_0.set(this, null);
        WORK_SLOT_1.set(this, null);
        slots.clear();
        Throwable failure = null;
        BindingLease lease = sharedLease;
        sharedLease = null;
        if (lease != null && !lease.isClosed()) {
            try {
                lease.close();
            } catch (RuntimeException error) {
                failure = error;
            } catch (Error error) {
                failure = error;
            }
        }
        try {
            scope.close();
        } catch (RuntimeException error) {
            failure = combineFailure(failure, error);
        } catch (Error error) {
            failure = combineFailure(failure, error);
        }
        if (!registration.isClosed()) {
            try {
                lifecycle.release(registration);
            } catch (RuntimeException error) {
                failure = combineFailure(failure, error);
            } catch (Error error) {
                failure = combineFailure(failure, error);
            }
        }
        if (failure instanceof Error) throw (Error) failure;
        if (failure != null) throw (RuntimeException) failure;
    }

    @SuppressWarnings("unchecked")
    private <R> PostedWork<R> acquireWork(Request request, R result, BindingScope.Installer<R> installer,
            SlotBinding.Releaser<R> releaser, Listener listener) {
        PostedWork<R> work = (PostedWork<R>) WORK_SLOT_0.getAndSet(this, null);
        if (work == null) {
            work = (PostedWork<R>) WORK_SLOT_1.getAndSet(this, null);
        }
        if (work == null) {
            work = new PostedWork<R>(this);
        }
        work.init(request, result, installer, releaser, listener);
        return work;
    }

    private void recycleWork(PostedWork<?> work) {
        if (closed) return;
        if (WORK_SLOT_0.compareAndSet(this, null, work)) {
            if (closed) WORK_SLOT_0.compareAndSet(this, work, null);
            return;
        }
        if (WORK_SLOT_1.compareAndSet(this, null, work)) {
            if (closed) WORK_SLOT_1.compareAndSet(this, work, null);
        }
    }

    /**
     * Returns the token of the cached same-epoch {@link BindingLease}, or replaces it with a fresh
     * lease when any lifecycle or resource epoch has advanced. Package-private accessors in tests
     * rely on the lease being closed on rotation and on {@link #close()}.
     */
    private WorkToken currentToken() {
        BindingLease current = sharedLease;
        if (current != null && !current.isClosed() && lifecycle.isCurrent(current.token())) {
            return current.token();
        }
        sharedLease = null;
        if (current != null && !current.isClosed()) {
            current.close();
        }
        BindingLease next = lifecycle.lease(LifecycleScope.ALL, allDependencies);
        sharedLease = next;
        return next.token();
    }

    /** Package-private for tests verifying same-epoch lease reuse and release on rotation/close. */
    BindingLease sharedLeaseForTest() { return sharedLease; }

    /** Package-private for tests verifying requests share the same WorkToken within one epoch. */
    static WorkToken tokenOf(Request request) { return request.token; }

    private <R> UpdateResult installFromMailbox(Request request, R result, BindingScope.Installer<R> installer,
            SlotBinding.Releaser<R> releaser) {
        dispatcher.checkOwner();
        if (closed || syncReleasingOnFailure(result, releaser)) {
            releaser.release(result);
            return UpdateResult.CLOSED;
        }
        // The mailbox already checked the lease token and the lifecycle; the drawable scope decides last.
        return installUnderGate(request, result, installer, releaser);
    }

    /** Syncs; if that throws, the result is released first. Returns whether the binding is now closed. */
    private <R> boolean syncReleasingOnFailure(R result, SlotBinding.Releaser<R> releaser) {
        try {
            sync();
        } catch (RuntimeException failure) {
            Throwable combined = releaseAfterFailure(result, releaser, failure);
            if (combined instanceof Error) throw (Error) combined;
            throw (RuntimeException) combined;
        } catch (Error failure) {
            Throwable combined = releaseAfterFailure(result, releaser, failure);
            throw (Error) combined;
        }
        return closed;
    }

    private static <R> Throwable releaseAfterFailure(R result, SlotBinding.Releaser<R> releaser, Throwable failure) {
        try {
            releaser.release(result);
            return failure;
        } catch (RuntimeException secondary) {
            return combineFailure(failure, secondary);
        } catch (Error secondary) {
            return combineFailure(failure, secondary);
        }
    }

    private <R> UpdateResult installUnderGate(Request request, R result, BindingScope.Installer<R> installer,
            SlotBinding.Releaser<R> releaser) {
        switch (scope.commit(request.stamp, result, installer, releaser)) {
            case COMMITTED: return UpdateResult.COMMITTED;
            case STALE: return UpdateResult.STALE;
            case NOT_BOUND: return UpdateResult.INACTIVE;
            case REJECTED: return UpdateResult.REJECTED;
            case CLOSED: return UpdateResult.CLOSED;
            default:
                throw new IllegalStateException(
                        "Request stamp for key \"" + request.stamp.key() + "\" belongs to a foreign BindingScope");
        }
    }

    private void claim(Request request) {
        Objects.requireNonNull(request, "request");
        if (request.owner != this) {
            throw new IllegalArgumentException(
                    "Request for key \"" + request.stamp.key() + "\" belongs to another MeguvizBinding");
        }
        if (!Request.USED.compareAndSet(request, 0, 1)) {
            throw new IllegalStateException(
                    "Request for key \"" + request.stamp.key() + "\" was already used");
        }
    }

    /** Package-private for tests verifying that a failed begin() does not leak a mailbox slot entry. */
    int slotCountForTest() { return slots.size(); }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("MeguvizBinding is closed");
    }

    private static Posting rejectedPosting(BoundedMailbox.Admission admission) {
        if (admission == BoundedMailbox.Admission.REJECTED_CAPACITY) return REJECTED_CAPACITY;
        if (admission == BoundedMailbox.Admission.REJECTED_CLOSED) return REJECTED_CLOSED;
        if (admission == BoundedMailbox.Admission.UNSUPPORTED) return UNSUPPORTED;
        return new Posting(admission, null);
    }

    static Throwable combineFailure(Throwable first, Throwable next) {
        if (first == null) return next;
        if (first == next) return first;
        if ((next instanceof Error && !(first instanceof Error))
                || (isFatal(next) && !isFatal(first))) {
            next.addSuppressed(first);
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    private static boolean isFatal(Throwable failure) {
        return failure instanceof VirtualMachineError
                || failure instanceof ThreadDeath
                || failure instanceof LinkageError;
    }

    private static RuntimeException rethrow(Throwable failure) {
        if (failure instanceof RuntimeException) return (RuntimeException) failure;
        if (failure instanceof Error) throw (Error) failure;
        return new IllegalStateException(failure);
    }

    private static final class PostedWork<R> implements Runnable {
        @SuppressWarnings("rawtypes")
        private static final AtomicIntegerFieldUpdater<PostedWork> STATE =
                AtomicIntegerFieldUpdater.newUpdater(PostedWork.class, "state");
        private final MeguvizBinding owner;
        final Runnable releaseTask = new ReleaseWork(this);
        private Request request;
        private R result;
        private BindingScope.Installer<R> installer;
        private SlotBinding.Releaser<R> releaser;
        private Listener listener;
        @SuppressWarnings("unused")
        private volatile int state;

        PostedWork(MeguvizBinding owner) {
            this.owner = owner;
        }

        void init(Request request, R result, BindingScope.Installer<R> installer,
                SlotBinding.Releaser<R> releaser, Listener listener) {
            this.request = request;
            this.result = result;
            this.installer = installer;
            this.releaser = releaser;
            this.listener = listener;
            this.state = 0;
        }

        private void clearPayload() {
            request = null;
            result = null;
            installer = null;
            releaser = null;
            listener = null;
        }

        @Override public void run() {
            if (!STATE.compareAndSet(this, 0, 1)) return;
            Request req = request;
            R res = result;
            BindingScope.Installer<R> inst = installer;
            SlotBinding.Releaser<R> rel = releaser;
            Listener list = listener;
            clearPayload();
            UpdateResult outcome;
            try {
                outcome = owner.installFromMailbox(req, res, inst, rel);
            } catch (Throwable failure) {
                if (isFatal(failure) || list == null) throw rethrow(failure);
                list.onFailure(failure);
                return;
            }
            // Deliver onResult outside the installer try-block so a throwing listener never
            // triggers onFailure for an already committed result.
            if (list != null) list.onResult(outcome);
        }

        void releaseAndRecycle() {
            if (STATE.compareAndSet(this, 0, 1)) {
                R res = result;
                SlotBinding.Releaser<R> rel = releaser;
                clearPayload();
                rel.release(res);
                // Only recycle if releaser completed cleanly without throwing.
                owner.recycleWork(this);
            } else {
                // run() already executed and cleared payload, and BoundedMailbox clears both
                // action and release before calling releaseTask.
                owner.recycleWork(this);
            }
        }
    }

    private static final class ReleaseWork implements Runnable {
        private final PostedWork<?> work;

        ReleaseWork(PostedWork<?> work) { this.work = work; }

        @Override public void run() { work.releaseAndRecycle(); }
    }
}
