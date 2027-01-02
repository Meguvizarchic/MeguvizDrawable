// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.lumen;

import android.graphics.drawable.Drawable;
import android.view.View;

import com.lumen.coacervation.engine.host.LumenContentSource;
import com.lumen.coacervation.engine.host.LumenSurfaceBinding;
import com.lumen.coacervation.engine.host.LumenSurfaceEnhancements;
import com.lumen.coacervation.engine.host.LumenSurfaceOptions;
import com.lumen.coacervation.engine.host.LumenSurfaceSession;

import io.github.jichuo1.meguviz.drawable.binding.BindingScope;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Puts Lumen surface bindings under the ownership rules of a drawable {@link BindingScope}. Lumen
 * keeps every material, sampling and animation decision; this bridge only owns registrations.
 *
 * <p>What it adds, each pinned by a device contract against the real Lumen session:</p>
 * <ul>
 *   <li><b>Exclusive property.</b> Lumen replaces the View's background, so a registration
 *       {@linkplain BindingScope#claim claims} that property in the scope. A recipe slot or a second
 *       registration for the same key is refused instead of fighting over the View.</li>
 *   <li><b>Idempotent updates.</b> {@link Registration#update} and
 *       {@link Registration#updateEnhancements} call Lumen only when the options or enhancements
 *       differ from the ones last applied.</li>
 *   <li><b>Honest status.</b> Lumen cannot see a host replacing the background and reports the
 *       binding as bound; the registration compares the View's background with the one Lumen
 *       installed and reports {@link Registration.Status#LOST}. Lumen unbinds on detach and does not
 *       rebind on its own; the registration reports {@link Registration.Status#UNBOUND} and
 *       {@link Registration#refresh} binds again with the latest options and enhancements.</li>
 *   <li><b>Release.</b> Closing the scope closes every registration and its claim, and clears the
 *       registration's View/source references to avoid retaining detached View trees. Always pass
 *       {@code ownsSession = false} for a shared {@link LumenSurfaceSession} so closing this bridge
 *       never pauses or closes the shared session. Closing a binding after the host replaced the
 *       background leaves the host's drawable in place (Lumen restores only its own).</li>
 * </ul>
 *
 * <p>Use {@link #bind} when sampling a {@link View} (nullable) and {@link #bindSource} when
 * sampling an explicit {@link LumenContentSource} (named separately to avoid Java overload
 * ambiguity on {@code bind(view, options, null)}). Never store a {@link Registration} as a value in
 * a {@code WeakHashMap<View, ...>} keyed by its target View. Every method must run on the thread
 * that created the bridge, which is also Lumen's required thread (the main thread).</p>
 */
public final class LumenSurfaceBridge implements AutoCloseable {
    /** The scope key used by {@link #bind(View, LumenSurfaceOptions, View)}. */
    public static final String BACKGROUND = "background";

    /** Outcome of {@link Registration#update}, {@link Registration#updateEnhancements} and {@link Registration#refresh}. */
    public enum UpdateResult {
        /** Bound with equal options/enhancements: nothing was done. */
        UNCHANGED,
        /** Lumen's binding was updated in place. */
        UPDATED,
        /** Lumen had unbound (for example on detach); a new binding was made with the latest options. */
        REBOUND,
        /** The scope is not bound, the View is detached or the session is closed; the options are remembered. */
        DEFERRED,
        /** The host replaced the View background; the bridge released its binding and applies nothing more. */
        LOST,
        CLOSED
    }

    private final Thread owner;
    private final LumenPrismBridge.ThreadChecker threadChecker;
    private final BindingScope scope;
    private final SurfaceBackend backend;
    private final boolean ownsSession;
    private final LumenBridgeSupport.DetachableCloser scopeCloser;
    private final List<Registration> registrations = new ArrayList<Registration>();
    private boolean closed;

    /**
     * @param ownsSession true if this bridge owns {@code session} and must close, pause and resume
     *        it (including closing {@code session} if construction validation fails); false for a
     *        session shared with other code
     */
    public LumenSurfaceBridge(BindingScope scope, LumenSurfaceSession session, boolean ownsSession) {
        this(scope, wrapSession(session), ownsSession, LumenBridgeSupport.SURFACE_MAIN_THREAD);
    }

    private static SurfaceBackend wrapSession(LumenSurfaceSession session) {
        return new SessionBackend(Objects.requireNonNull(session, "session"));
    }

    /** Package-private seam for pure-JVM contract tests without Android Looper. */
    LumenSurfaceBridge(BindingScope scope, SurfaceBackend backend, boolean ownsSession) {
        this(scope, backend, ownsSession, LumenBridgeSupport.NO_OP_THREAD_CHECKER);
    }

    /** Package-private seam for pure-JVM contract tests that also verify thread checking. */
    LumenSurfaceBridge(BindingScope scope, SurfaceBackend backend, boolean ownsSession,
            LumenPrismBridge.ThreadChecker threadChecker) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.ownsSession = ownsSession;
        LumenBridgeSupport.DetachableCloser closer = new LumenBridgeSupport.DetachableCloser(this::close);
        try {
            Objects.requireNonNull(threadChecker, "threadChecker").check();
            Objects.requireNonNull(scope, "scope");
            scope.own(closer);
        } catch (RuntimeException failure) {
            closer.detach();
            throw LumenBridgeSupport.rollback(ownsSession ? backend::close : null, failure);
        } catch (Error failure) {
            closer.detach();
            throw LumenBridgeSupport.rollbackError(ownsSession ? backend::close : null, failure);
        }
        this.threadChecker = threadChecker;
        this.owner = Thread.currentThread();
        this.scope = scope;
        this.scopeCloser = closer;
    }

    /** Binds {@code view}'s background under the {@value #BACKGROUND} key. */
    public Registration bind(View view, LumenSurfaceOptions options, View source) {
        return bind(BACKGROUND, view, options, source);
    }

    /**
     * Claims {@code key} in the scope, then asks Lumen to bind the View. Throws if the key is already
     * claimed or used by a slot, in which case Lumen is not touched. The first binding is made
     * immediately; later changes follow the rules of {@link Registration#update}.
     *
     * @param source the content View Lumen samples, or null; it must not contain the surface
     */
    public Registration bind(String key, View view, LumenSurfaceOptions options, View source) {
        Objects.requireNonNull(view, "view");
        return bindInternal(key, view, options, source, null, null);
    }

    /** Binds {@code view}'s background under {@value #BACKGROUND} with {@link LumenSurfaceEnhancements}. */
    public Registration bind(View view, LumenSurfaceOptions options, View source, LumenSurfaceEnhancements enhancements) {
        return bind(BACKGROUND, view, options, source, enhancements);
    }

    /**
     * Claims {@code key} in the scope and binds {@code view} with a View {@code source} (nullable)
     * and non-null {@link LumenSurfaceEnhancements}.
     */
    public Registration bind(String key, View view, LumenSurfaceOptions options, View source,
            LumenSurfaceEnhancements enhancements) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(enhancements, "enhancements");
        return bindInternal(key, view, options, source, null, enhancements);
    }

    /**
     * Binds {@code view}'s background under {@value #BACKGROUND} using an explicit non-null
     * {@link LumenContentSource} (named {@code bindSource} to prevent Java overload ambiguity with
     * {@code bind(view, options, null)}).
     */
    public Registration bindSource(View view, LumenSurfaceOptions options, LumenContentSource source) {
        return bindSource(BACKGROUND, view, options, source);
    }

    /**
     * Claims {@code key} in the scope and binds {@code view} sampling an explicit
     * {@link LumenContentSource} (non-null).
     */
    public Registration bindSource(String key, View view, LumenSurfaceOptions options, LumenContentSource source) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(source, "source");
        return bindInternal(key, view, options, null, source, null);
    }

    /**
     * Binds {@code view}'s background under {@value #BACKGROUND} using an explicit
     * {@link LumenContentSource} and {@link LumenSurfaceEnhancements}.
     */
    public Registration bindSource(View view, LumenSurfaceOptions options, LumenContentSource source,
            LumenSurfaceEnhancements enhancements) {
        return bindSource(BACKGROUND, view, options, source, enhancements);
    }

    /**
     * Claims {@code key} in the scope and binds {@code view} sampling an explicit
     * {@link LumenContentSource} with {@link LumenSurfaceEnhancements}.
     */
    public Registration bindSource(String key, View view, LumenSurfaceOptions options, LumenContentSource source,
            LumenSurfaceEnhancements enhancements) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(enhancements, "enhancements");
        return bindInternal(key, view, options, null, source, enhancements);
    }

    /** Package-private helper shared by public bind methods and pure-JVM contract tests. */
    Registration bindInternal(String key, View view, LumenSurfaceOptions options, View source,
            LumenContentSource contentSource, LumenSurfaceEnhancements enhancements) {
        checkOwner();
        requireOpen();
        Objects.requireNonNull(options, "options");
        if (backend.isClosed()) {
            throw new IllegalStateException("Cannot bind key \"" + key + "\": LumenSurfaceSession is closed");
        }
        BindingScope.Claim claim = scope.claim(key);
        Registration registration = new Registration(this, claim, view, source, contentSource, options, enhancements);
        try {
            registration.bindNow();
        } catch (RuntimeException failure) {
            throw LumenBridgeSupport.rollback(registration::abandon, failure);
        } catch (Error failure) {
            throw LumenBridgeSupport.rollbackError(registration::abandon, failure);
        }
        registrations.add(registration);
        return registration;
    }

    /** Pauses Lumen drawing for the whole session; only the session's owner may. */
    public void pause() {
        checkOwner();
        requireOpen();
        if (!ownsSession) {
            throw new IllegalStateException(
                    "Cannot pause a shared LumenSurfaceSession; pass ownsSession = true only when the bridge owns it");
        }
        backend.pause();
    }

    public void resume() {
        checkOwner();
        requireOpen();
        if (!ownsSession) {
            throw new IllegalStateException(
                    "Cannot resume a shared LumenSurfaceSession; pass ownsSession = true only when the bridge owns it");
        }
        backend.resume();
    }

    public boolean isClosed() {
        checkOwner();
        return closed;
    }

    /** Idempotent. Closes all registrations, then the session if owned; the first failure is rethrown. */
    @Override public void close() {
        checkOwner();
        if (closed) return;
        closed = true;
        scopeCloser.detach();
        LumenBridgeSupport.closeBridge(registrations, Registration::close, ownsSession, backend::close);
    }

    static Throwable accumulate(Throwable first, Throwable next) {
        return LumenBridgeSupport.accumulate(first, next);
    }

    private void checkOwner() {
        LumenBridgeSupport.checkOwnerThread(threadChecker, owner, "LumenSurfaceBridge");
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("LumenSurfaceBridge is closed");
    }

    private void forget(Registration registration) {
        registrations.remove(registration);
    }

    interface BoundSurface {
        boolean isBound();
        void update(LumenSurfaceOptions options);
        void updateEnhancements(LumenSurfaceEnhancements enhancements);
        void close();
    }

    interface SurfaceBackend {
        boolean isClosed();
        void pause();
        void resume();
        void close();
        BoundSurface bindView(View view, LumenSurfaceOptions options, View source, LumenSurfaceEnhancements enhancements);
        BoundSurface bindSource(View view, LumenSurfaceOptions options, LumenContentSource source,
                LumenSurfaceEnhancements enhancements);
        Object backgroundOf(View view);
        boolean isAttached(View view);
    }

    private static final class SessionBackend implements SurfaceBackend {
        private final LumenSurfaceSession session;

        SessionBackend(LumenSurfaceSession session) { this.session = session; }

        @Override public boolean isClosed() { return session.isClosed(); }
        @Override public void pause() { session.pause(); }
        @Override public void resume() { session.resume(); }
        @Override public void close() { session.close(); }

        @Override public BoundSurface bindView(View view, LumenSurfaceOptions options, View source,
                LumenSurfaceEnhancements enhancements) {
            LumenSurfaceBinding binding = enhancements != null
                    ? session.bind(view, options, source, enhancements)
                    : session.bind(view, options, source);
            return new SessionBoundSurface(binding);
        }

        @Override public BoundSurface bindSource(View view, LumenSurfaceOptions options, LumenContentSource source,
                LumenSurfaceEnhancements enhancements) {
            LumenSurfaceBinding binding = enhancements != null
                    ? session.bindSource(view, options, source, enhancements)
                    : session.bindSource(view, options, source);
            return new SessionBoundSurface(binding);
        }

        @Override public Drawable backgroundOf(View view) { return view.getBackground(); }
        @Override public boolean isAttached(View view) { return view.isAttachedToWindow(); }
    }

    private static final class SessionBoundSurface implements BoundSurface {
        private final LumenSurfaceBinding binding;

        SessionBoundSurface(LumenSurfaceBinding binding) { this.binding = binding; }

        @Override public boolean isBound() { return binding.isBound(); }
        @Override public void update(LumenSurfaceOptions options) { binding.update(options); }
        @Override public void updateEnhancements(LumenSurfaceEnhancements enhancements) {
            binding.updateEnhancements(enhancements);
        }
        @Override public void close() { binding.close(); }
    }

    /** One View whose background Lumen draws, owned through a scope claim. */
    public static final class Registration implements AutoCloseable {
        public enum Status {
            /** Lumen is bound and the View still shows the background Lumen installed. */
            BOUND,
            /** Lumen is not bound (detached, session closed or superseded); {@link #refresh} may rebind. */
            UNBOUND,
            /** The host replaced the View background. */
            LOST,
            CLOSED
        }

        private final LumenSurfaceBridge bridge;
        private final BindingScope.Claim claim;
        private View view;
        private View source;
        // Reflection anchor verified by LumenSurfaceBridgeTest: must remain named `contentSource`.
        private LumenContentSource contentSource;
        private LumenSurfaceOptions desired;
        private LumenSurfaceOptions applied;
        private LumenSurfaceEnhancements desiredEnhancements;
        private LumenSurfaceEnhancements appliedEnhancements;
        private BoundSurface binding;
        private Object installed;
        private boolean lost;
        private boolean closed;

        private Registration(LumenSurfaceBridge bridge, BindingScope.Claim claim, View view, View source,
                LumenContentSource contentSource, LumenSurfaceOptions desired,
                LumenSurfaceEnhancements desiredEnhancements) {
            this.bridge = bridge;
            this.claim = claim;
            this.view = view;
            this.source = source;
            this.contentSource = contentSource;
            this.desired = desired;
            this.desiredEnhancements = desiredEnhancements;
        }

        /** The scope key this registration holds. */
        public String key() { return claim.key(); }

        /** The options most recently requested, applied or not. */
        public LumenSurfaceOptions options() {
            bridge.checkOwner();
            return desired;
        }

        /** The enhancements most recently requested, or null if none were configured. */
        public LumenSurfaceEnhancements enhancements() {
            bridge.checkOwner();
            return desiredEnhancements;
        }

        public Status status() {
            bridge.checkOwner();
            if (closed) return Status.CLOSED;
            if (lost) return Status.LOST;
            if (binding == null || !binding.isBound() || bridge.backend.isClosed()) return Status.UNBOUND;
            return bridge.backend.backgroundOf(view) == installed ? Status.BOUND : Status.LOST;
        }

        /**
         * Requests {@code options}. Calls Lumen only if they differ from the ones last applied, and
         * rebinds if Lumen had unbound. While the scope is suspended, the View is detached or the
         * session is closed, the options are remembered and applied by {@link #refresh}.
         */
        public UpdateResult update(LumenSurfaceOptions options) {
            bridge.checkOwner();
            Objects.requireNonNull(options, "options");
            if (closed) return UpdateResult.CLOSED;
            desired = options;
            return apply();
        }

        /**
         * Requests {@code enhancements}. Calls Lumen only if they differ from the ones last applied,
         * and rebinds if Lumen had unbound.
         */
        public UpdateResult updateEnhancements(LumenSurfaceEnhancements enhancements) {
            bridge.checkOwner();
            Objects.requireNonNull(enhancements, "enhancements");
            if (closed) return UpdateResult.CLOSED;
            desiredEnhancements = enhancements;
            return apply();
        }

        /** Requests both {@code options} and {@code enhancements} in one idempotent apply step. */
        public UpdateResult update(LumenSurfaceOptions options, LumenSurfaceEnhancements enhancements) {
            bridge.checkOwner();
            Objects.requireNonNull(options, "options");
            Objects.requireNonNull(enhancements, "enhancements");
            if (closed) return UpdateResult.CLOSED;
            desired = options;
            desiredEnhancements = enhancements;
            return apply();
        }

        /** Re-evaluates the registration, for example after the scope resumed or the View reattached. */
        public UpdateResult refresh() {
            bridge.checkOwner();
            if (closed) return UpdateResult.CLOSED;
            return apply();
        }

        /** Releases the Lumen binding and the claim. Idempotent. Never overwrites a host replacement. */
        @Override public void close() {
            bridge.checkOwner();
            if (closed) return;
            teardown(true);
        }

        private void bindNow() {
            BoundSurface next = contentSource != null
                    ? bridge.backend.bindSource(view, desired, contentSource, desiredEnhancements)
                    : bridge.backend.bindView(view, desired, source, desiredEnhancements);
            Object bg;
            try {
                bg = bridge.backend.backgroundOf(view);
            } catch (RuntimeException failure) {
                throw LumenBridgeSupport.rollback(next::close, failure);
            } catch (Error failure) {
                throw LumenBridgeSupport.rollbackError(next::close, failure);
            }
            binding = next;
            installed = bg;
            applied = desired;
            appliedEnhancements = desiredEnhancements;
        }

        /** Undoes a bind that failed half way, without going through the bridge's bookkeeping. */
        private void abandon() {
            teardown(false);
        }

        private void teardown(boolean forgetFromBridge) {
            closed = true;
            LumenBridgeSupport.closeRegistration(this::releaseBinding, claim, () -> {
                clearTargets();
                if (forgetFromBridge) bridge.forget(this);
            });
        }

        private void clearTargets() {
            view = null;
            source = null;
            contentSource = null;
        }

        private UpdateResult apply() {
            if (lost) return UpdateResult.LOST;
            if (binding != null && binding.isBound() && !bridge.backend.isClosed()) {
                if (bridge.backend.backgroundOf(view) != installed) {
                    // Lumen cannot tell; the View can. Stop drawing and leave the host's drawable alone.
                    lost = true;
                    releaseBinding();
                    return UpdateResult.LOST;
                }
                if (bridge.scope.state() != BindingScope.State.BOUND) return UpdateResult.DEFERRED;
                boolean optionsChanged = !desired.equals(applied);
                boolean enhancementsChanged = desiredEnhancements != null
                        && !desiredEnhancements.equals(appliedEnhancements);
                if (!optionsChanged && !enhancementsChanged) return UpdateResult.UNCHANGED;
                if (optionsChanged) {
                    binding.update(desired);
                    applied = desired;
                    // Refresh immediately so a subsequent updateEnhancements() failure cannot leave
                    // a stale installed reference and trigger a false LOST on the next status/refresh.
                    installed = binding.isBound() ? bridge.backend.backgroundOf(view) : null;
                }
                if (enhancementsChanged) {
                    binding.updateEnhancements(desiredEnhancements);
                    appliedEnhancements = desiredEnhancements;
                    installed = binding.isBound() ? bridge.backend.backgroundOf(view) : null;
                }
                return UpdateResult.UPDATED;
            }
            // Lumen is not bound: it unbound on detach, the session closed, or a newer binding superseded it.
            if (binding != null) releaseBinding();
            if (bridge.backend.isClosed() || bridge.scope.state() != BindingScope.State.BOUND
                    || !bridge.backend.isAttached(view)) {
                return UpdateResult.DEFERRED;
            }
            bindNow();
            return UpdateResult.REBOUND;
        }

        /**
         * Closes Lumen's binding and forgets it. Closing an already unbound binding is harmless, and
         * Lumen restores only its own background, so a host replacement is never overwritten.
         */
        private void releaseBinding() {
            BoundSurface current = binding;
            binding = null;
            installed = null;
            applied = null;
            appliedEnhancements = null;
            if (current != null) current.close();
        }
    }
}
