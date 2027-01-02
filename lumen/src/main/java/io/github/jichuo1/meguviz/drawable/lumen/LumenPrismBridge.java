// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.lumen;

import android.view.View;

import com.lumen.coacervation.engine.host.LumenPrismGlass;
import com.lumen.coacervation.engine.host.LumenPrismOptions;
import com.lumen.coacervation.engine.host.LumenSurfaceSession;
import com.lumen.coacervation.engine.model.LumenPalette;

import io.github.jichuo1.meguviz.drawable.binding.BindingScope;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Opt-in managed adapter and static factories that bind {@link LumenPrismGlass} under the
 * ownership rules of a drawable {@link BindingScope}.
 *
 * <p><b>Choosing an entry point:</b> use {@link #attach(BindingScope)} or
 * {@link #attach(BindingScope, LumenSurfaceSession, boolean)} when binding multiple prism Views
 * under one scope (or when the bridge should own and close a dedicated {@link LumenSurfaceSession});
 * pass {@code ownsSession = false} whenever sharing a session with other code. Use the one-shot
 * static {@link #bind(BindingScope, View, LumenPalette, LumenPrismOptions, LumenSurfaceSession, View)}
 * factories for a single prism View without managing a bridge object.</p>
 *
 * <p>Every call strictly enforces the main thread (and the thread that created the adapter),
 * rolls back the scope claim on any construction failure, detects host background replacement,
 * clears View references on {@link Registration#close()}, promotes fatal {@link Error}s during
 * teardown, and makes {@link #close()} idempotent. Never store a {@link Registration} as a value in
 * a {@code WeakHashMap<View, ...>} keyed by its target View.</p>
 */
public final class LumenPrismBridge implements AutoCloseable {
    /** The default scope key claimed for a prism glass surface. */
    public static final String BACKGROUND = LumenSurfaceBridge.BACKGROUND;

    private final Thread owner;
    private final ThreadChecker threadChecker;
    private final BindingScope scope;
    private final PrismBackend backend;
    private final boolean ownsSession;
    private final LumenBridgeSupport.DetachableCloser scopeCloser;
    private final List<Registration> registrations = new ArrayList<Registration>();
    private boolean closed;

    private LumenPrismBridge(BindingScope scope, PrismBackend backend, boolean ownsSession,
            ThreadChecker threadChecker) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.ownsSession = ownsSession;
        LumenBridgeSupport.DetachableCloser closer = new LumenBridgeSupport.DetachableCloser(this::close);
        try {
            Objects.requireNonNull(threadChecker, "threadChecker").check();
            Objects.requireNonNull(scope, "scope");
            scope.own(closer);
        } catch (RuntimeException failure) {
            closer.detach();
            throw LumenBridgeSupport.rollback(ownsSession ? backend::closeSession : null, failure);
        } catch (Error failure) {
            closer.detach();
            throw LumenBridgeSupport.rollbackError(ownsSession ? backend::closeSession : null, failure);
        }
        this.threadChecker = threadChecker;
        this.owner = Thread.currentThread();
        this.scope = scope;
        this.scopeCloser = closer;
    }

    /** Creates a managed prism bridge without a shared {@link LumenSurfaceSession}. */
    public static LumenPrismBridge attach(BindingScope scope) {
        return new LumenPrismBridge(scope, new AndroidPrismBackend(null), false, LumenBridgeSupport.PRISM_MAIN_THREAD);
    }

    /**
     * Creates a managed prism bridge backed by {@code session}.
     *
     * @param session optional shared or owned {@link LumenSurfaceSession}; may be null when
     *        {@code ownsSession} is false
     * @param ownsSession true if this bridge must close {@code session} when the bridge or scope
     *        closes (or if construction validation fails)
     */
    public static LumenPrismBridge attach(BindingScope scope, LumenSurfaceSession session, boolean ownsSession) {
        if (ownsSession && session == null) throw new NullPointerException("session");
        return new LumenPrismBridge(scope, new AndroidPrismBackend(session), ownsSession,
                LumenBridgeSupport.PRISM_MAIN_THREAD);
    }

    /** Package-private seam for pure-JVM contract tests. */
    static LumenPrismBridge attachForTest(BindingScope scope, PrismBackend backend, boolean ownsSession,
            ThreadChecker threadChecker) {
        return new LumenPrismBridge(scope, backend, ownsSession, threadChecker);
    }

    /**
     * One-shot static factory that claims {@value #BACKGROUND} in {@code scope} and binds a
     * {@link LumenPrismGlass} whose lifetime follows {@code scope}.
     */
    public static Registration bind(BindingScope scope, View view, LumenPalette palette,
            LumenPrismOptions options, LumenSurfaceSession session, View source) {
        return bind(scope, BACKGROUND, view, palette, options, session, source);
    }

    /**
     * One-shot static factory that claims {@code key} in {@code scope} and binds a
     * {@link LumenPrismGlass} whose lifetime follows {@code scope}.
     */
    public static Registration bind(BindingScope scope, String key, View view, LumenPalette palette,
            LumenPrismOptions options, LumenSurfaceSession session, View source) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(palette, "palette");
        Objects.requireNonNull(options, "options");
        return bindOneShot(scope, key, view, palette, options, source, new AndroidPrismBackend(session),
                LumenBridgeSupport.PRISM_MAIN_THREAD);
    }

    /** Package-private one-shot seam for pure-JVM contract tests. */
    static Registration bindOneShot(BindingScope scope, String key, View view, LumenPalette palette,
            LumenPrismOptions options, View source, PrismBackend backend, ThreadChecker threadChecker) {
        Objects.requireNonNull(threadChecker, "threadChecker").check();
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(palette, "palette");
        Objects.requireNonNull(options, "options");
        if (backend.isSessionClosed()) {
            throw new IllegalStateException("Cannot bind prism key \"" + key + "\": LumenSurfaceSession is closed");
        }
        BindingScope.Claim claim = scope.claim(key);
        Registration registration = new Registration(
                null, threadChecker, Thread.currentThread(), backend, claim, view, palette, options);
        LumenBridgeSupport.DetachableCloser closer = new LumenBridgeSupport.DetachableCloser(registration::close);
        registration.setScopeCloser(closer);
        try {
            scope.own(closer);
            registration.bindNow(source);
        } catch (RuntimeException failure) {
            throw LumenBridgeSupport.rollback(registration::abandon, failure);
        } catch (Error failure) {
            throw LumenBridgeSupport.rollbackError(registration::abandon, failure);
        }
        return registration;
    }

    /** Claims {@value #BACKGROUND} in the scope and binds a {@link LumenPrismGlass} onto {@code view}. */
    public Registration bind(View view, LumenPalette palette, LumenPrismOptions options, View source) {
        return bind(BACKGROUND, view, palette, options, source);
    }

    /**
     * Claims {@code key} in the scope and binds a {@link LumenPrismGlass} onto {@code view}.
     * On any failure the scope claim is released cleanly before rethrowing.
     */
    public Registration bind(String key, View view, LumenPalette palette, LumenPrismOptions options, View source) {
        Objects.requireNonNull(view, "view");
        return bindInternal(key, view, palette, options, source);
    }

    /** Package-private bind path shared by public {@link #bind} and pure-JVM contract tests. */
    Registration bindInternal(String key, View view, LumenPalette palette, LumenPrismOptions options, View source) {
        checkOwner();
        requireOpen();
        Objects.requireNonNull(palette, "palette");
        Objects.requireNonNull(options, "options");
        if (backend.isSessionClosed()) {
            throw new IllegalStateException("Cannot bind prism key \"" + key + "\": LumenSurfaceSession is closed");
        }
        BindingScope.Claim claim = scope.claim(key);
        Registration registration = new Registration(this, threadChecker, owner, backend, claim, view, palette, options);
        try {
            registration.bindNow(source);
        } catch (RuntimeException failure) {
            throw LumenBridgeSupport.rollback(registration::abandon, failure);
        } catch (Error failure) {
            throw LumenBridgeSupport.rollbackError(registration::abandon, failure);
        }
        registrations.add(registration);
        return registration;
    }

    public boolean isClosed() {
        checkOwner();
        return closed;
    }

    /** Idempotent. Closes all registrations in LIFO order, then the session if owned; promotes fatal {@link Error}s. */
    @Override public void close() {
        checkOwner();
        if (closed) return;
        closed = true;
        scopeCloser.detach();
        LumenBridgeSupport.closeBridge(registrations, Registration::close, ownsSession, backend::closeSession);
    }

    private void checkOwner() {
        LumenBridgeSupport.checkOwnerThread(threadChecker, owner, "LumenPrismBridge");
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("LumenPrismBridge is closed");
    }

    private void forget(Registration registration) {
        registrations.remove(registration);
    }

    interface ThreadChecker {
        void check();
    }

    interface BoundPrism {
        boolean isClosed();
        void update(LumenPrismOptions options);
        void updatePalette(LumenPalette palette);
        void notifyPositionChanged();
        void setMaterialOpacity(float opacity);
        void close();
    }

    interface PrismBackend {
        boolean isSessionClosed();
        void closeSession();
        BoundPrism create(View view, LumenPalette palette, LumenPrismOptions options, View source);
        Object backgroundOf(View view);
    }

    private static final class AndroidPrismBackend implements PrismBackend {
        private final LumenSurfaceSession session;

        AndroidPrismBackend(LumenSurfaceSession session) { this.session = session; }

        @Override public boolean isSessionClosed() { return session != null && session.isClosed(); }

        @Override public void closeSession() {
            if (session != null) session.close();
        }

        @Override public BoundPrism create(View view, LumenPalette palette, LumenPrismOptions options, View source) {
            final LumenPrismGlass glass = new LumenPrismGlass(view, palette, options, session, source);
            return new BoundPrism() {
                @Override public boolean isClosed() { return glass.isClosed(); }
                @Override public void update(LumenPrismOptions next) { glass.update(next); }
                @Override public void updatePalette(LumenPalette next) { glass.updatePalette(next); }
                @Override public void notifyPositionChanged() { glass.notifyPositionChanged(); }
                @Override public void setMaterialOpacity(float opacity) { glass.setMaterialOpacity(opacity); }
                @Override public void close() { glass.close(); }
            };
        }

        @Override public Object backgroundOf(View view) { return view.getBackground(); }
    }

    /** One View whose background is driven by {@link LumenPrismGlass} under a scope claim. */
    public static final class Registration implements AutoCloseable {
        private final LumenPrismBridge bridge;
        private final ThreadChecker threadChecker;
        private final Thread owner;
        private final PrismBackend backend;
        private final BindingScope.Claim claim;
        private View view;
        private LumenBridgeSupport.DetachableCloser scopeCloser;
        private LumenPalette appliedPalette;
        private LumenPrismOptions appliedOptions;
        private BoundPrism glass;
        private Object installed;
        private boolean lost;
        private boolean closed;

        private Registration(LumenPrismBridge bridge, ThreadChecker threadChecker, Thread owner,
                PrismBackend backend, BindingScope.Claim claim, View view,
                LumenPalette palette, LumenPrismOptions options) {
            this.bridge = bridge;
            this.threadChecker = threadChecker;
            this.owner = owner;
            this.backend = backend;
            this.claim = claim;
            this.view = view;
            this.appliedPalette = palette;
            this.appliedOptions = options;
        }

        void setScopeCloser(LumenBridgeSupport.DetachableCloser closer) { this.scopeCloser = closer; }

        /** The scope key this registration holds. */
        public String key() { return claim.key(); }

        /** The most recently applied {@link LumenPrismOptions}. */
        public LumenPrismOptions options() {
            checkOwner();
            return appliedOptions;
        }

        /** The most recently applied {@link LumenPalette}. */
        public LumenPalette palette() {
            checkOwner();
            return appliedPalette;
        }

        public boolean isClosed() {
            checkOwner();
            return closed;
        }

        /** True while open, bound, and the View still displays the background installed by Lumen. */
        public boolean isOwned() {
            checkOwner();
            if (closed || lost || glass == null || glass.isClosed()) return false;
            if (backend.backgroundOf(view) != installed) {
                lost = true;
                releaseGlass();
                return false;
            }
            return true;
        }

        /**
         * Updates {@link LumenPrismOptions} idempotently. Returns true if forwarded to Lumen, false
         * if unchanged, closed, or ownership was lost to a host background replacement.
         */
        public boolean update(LumenPrismOptions options) {
            checkOwner();
            Objects.requireNonNull(options, "options");
            if (!isOwned()) return false;
            if (options.equals(appliedOptions)) return false;
            glass.update(options);
            installed = glass.isClosed() ? null : backend.backgroundOf(view);
            appliedOptions = options;
            return true;
        }

        /**
         * Updates {@link LumenPalette} idempotently. Returns true if forwarded to Lumen, false if
         * unchanged, closed, or ownership was lost.
         */
        public boolean updatePalette(LumenPalette palette) {
            checkOwner();
            Objects.requireNonNull(palette, "palette");
            if (!isOwned()) return false;
            if (palette.equals(appliedPalette)) return false;
            glass.updatePalette(palette);
            appliedPalette = palette;
            return true;
        }

        /** Notifies Lumen that the View or its sampling ancestors moved. No-op when closed or lost. */
        public void notifyPositionChanged() {
            checkOwner();
            if (isOwned()) glass.notifyPositionChanged();
        }

        /** Sets the material opacity on the underlying prism glass. No-op when closed or lost. */
        public void setMaterialOpacity(float opacity) {
            checkOwner();
            if (isOwned()) glass.setMaterialOpacity(opacity);
        }

        /** Releases the prism glass and its scope claim. Idempotent; promotes fatal {@link Error}s. */
        @Override public void close() {
            checkOwner();
            if (closed) return;
            teardown(true);
        }

        private void bindNow(View source) {
            BoundPrism created = backend.create(view, appliedPalette, appliedOptions, source);
            Object bg;
            try {
                bg = backend.backgroundOf(view);
            } catch (RuntimeException failure) {
                throw LumenBridgeSupport.rollback(created::close, failure);
            } catch (Error failure) {
                throw LumenBridgeSupport.rollbackError(created::close, failure);
            }
            glass = created;
            installed = bg;
        }

        private void abandon() {
            teardown(false);
        }

        private void teardown(boolean forgetFromBridge) {
            closed = true;
            if (scopeCloser != null) scopeCloser.detach();
            LumenBridgeSupport.closeRegistration(this::releaseGlass, claim, () -> {
                view = null;
                if (forgetFromBridge && bridge != null) bridge.forget(this);
            });
        }

        private void releaseGlass() {
            BoundPrism current = glass;
            glass = null;
            installed = null;
            if (current != null) current.close();
        }

        private void checkOwner() {
            LumenBridgeSupport.checkOwnerThread(threadChecker, owner, "LumenPrismBridge.Registration");
        }
    }
}
