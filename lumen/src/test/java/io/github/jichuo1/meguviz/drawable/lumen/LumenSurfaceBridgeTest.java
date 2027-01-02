// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.lumen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.graphics.Canvas;
import android.view.View;

import com.lumen.coacervation.engine.host.LumenContentSource;
import com.lumen.coacervation.engine.host.LumenSurfaceEnhancements;
import com.lumen.coacervation.engine.host.LumenSurfaceLightOptions;
import com.lumen.coacervation.engine.host.LumenSurfaceOptions;
import com.lumen.coacervation.engine.host.LumenSurfacePresets;

import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.lumen.LumenSurfaceBridge.Registration;
import io.github.jichuo1.meguviz.drawable.lumen.LumenSurfaceBridge.UpdateResult;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** Pure-JVM contract tests for {@link LumenSurfaceBridge} 1.6.6 content-source and enhancements support. */
public final class LumenSurfaceBridgeTest {
    private static final BindingEnvironment ENV = new BindingEnvironment(1, 0);

    private static BindingScope boundScope() {
        BindingScope scope = new BindingScope(1);
        scope.bind(ENV);
        return scope;
    }

    private static LumenContentSource dummySource() {
        return new LumenContentSource() {
            @Override public View getCoordinateView() { return null; }
            @Override public void drawContent(Canvas canvas) { }
        };
    }

    @Test public void bindSourceAndEnhancementsUpdateIdempotentlyAndRebindWithLatest() {
        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, false);
        LumenContentSource source = dummySource();
        LumenSurfaceOptions initial = new LumenSurfaceOptions();
        LumenSurfaceEnhancements enh = new LumenSurfaceEnhancements();

        Registration reg = bridge.bindInternal("surface", null, initial, null, source, enh);
        assertEquals("surface", reg.key());
        assertEquals(Registration.Status.BOUND, reg.status());
        assertSame(enh, reg.enhancements());
        assertEquals(1, backend.bindSourceCalls);
        assertEquals(0, backend.bindViewCalls);
        assertSame(source, backend.lastSource);
        assertEquals(enh, backend.lastEnhancements);

        // Identical options and enhancements are no-ops.
        assertEquals(UpdateResult.UNCHANGED, reg.update(new LumenSurfaceOptions()));
        assertEquals(UpdateResult.UNCHANGED, reg.updateEnhancements(new LumenSurfaceEnhancements()));
        assertEquals(UpdateResult.UNCHANGED, reg.update(new LumenSurfaceOptions(), new LumenSurfaceEnhancements()));
        assertEquals(0, backend.lastBinding.optionUpdates);
        assertEquals(0, backend.lastBinding.enhancementUpdates);

        // Changing only enhancements forwards updateEnhancements without touching options.
        LumenSurfaceEnhancements enh2 = enh.copy(
                enh.getGeometry(),
                enh.getProgressiveBlur(),
                enh.getPress(),
                new LumenSurfaceLightOptions(true, 215f, 0.65f, 1f, 0.8f, 18f, 2f, true, 0.25f, 120L),
                enh.getMaterial(),
                enh.getQuality(),
                enh.getDebug());
        assertEquals(UpdateResult.UPDATED, reg.updateEnhancements(enh2));
        assertEquals(0, backend.lastBinding.optionUpdates);
        assertEquals(1, backend.lastBinding.enhancementUpdates);
        assertEquals(UpdateResult.UNCHANGED, reg.updateEnhancements(enh2));

        // Changing options updates in place and refreshes recorded background (e.g. options.enabled toggle).
        LumenSurfaceOptions second = LumenSurfacePresets.staticPanel();
        backend.swapBackgroundOnUpdate = true;
        assertEquals(UpdateResult.UPDATED, reg.update(second));
        assertEquals(1, backend.lastBinding.optionUpdates);
        assertEquals(1, backend.lastBinding.enhancementUpdates);
        assertEquals("toggling background during Lumen update must not false-trigger LOST",
                Registration.Status.BOUND, reg.status());

        // Detach (Lumen unbinds) -> UNBOUND, then refresh rebinds through bindSource with latest options/enhancements.
        backend.lastBinding.bound = false;
        assertEquals(Registration.Status.UNBOUND, reg.status());
        backend.attached = false;
        assertEquals(UpdateResult.DEFERRED, reg.refresh());
        backend.attached = true;
        assertEquals(UpdateResult.REBOUND, reg.refresh());
        assertEquals(2, backend.bindSourceCalls);
        assertEquals(second, backend.lastOptions);
        assertEquals(enh2, backend.lastEnhancements);
        assertEquals(Registration.Status.BOUND, reg.status());

        // Host replacing background transitions permanently to LOST without overwriting.
        backend.currentBackground = new Object();
        assertEquals(Registration.Status.LOST, reg.status());
        assertEquals(UpdateResult.LOST, reg.update(initial));
        assertTrue(backend.lastBinding.closed);

        scope.close();
        assertTrue(bridge.isClosed());
        assertEquals(Registration.Status.CLOSED, reg.status());
        assertEquals("shared session must not be closed by bridge", 0, backend.closeCalls);
    }

    @Test public void bindFailureRollsBackClaimForBothRuntimeExceptionAndError() {
        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, true);

        backend.failBind = new IllegalStateException("bind-boom");
        try {
            bridge.bindInternal("card", null, new LumenSurfaceOptions(), null, dummySource(), null);
            fail("bind failure must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("bind-boom", expected.getMessage());
        }

        backend.failBind = new LinkageError("fatal-bind");
        try {
            bridge.bindInternal("card", null, new LumenSurfaceOptions(), null, dummySource(), null);
            fail("fatal Error during bind must propagate");
        } catch (LinkageError expected) {
            assertEquals("fatal-bind", expected.getMessage());
        }

        // Claim was rolled back on both failures so the key can be bound cleanly now.
        backend.failBind = null;
        Registration ok = bridge.bindInternal("card", null, new LumenSurfaceOptions(), null, dummySource(),
                new LumenSurfaceEnhancements());
        assertEquals(Registration.Status.BOUND, ok.status());
        assertNull(new LumenSurfaceBridge(boundScope(), new FakeSurfaceBackend(), false)
                .bindInternal("plain", null, new LumenSurfaceOptions(), null, null, null).enhancements());
        bridge.close();
        assertEquals(1, backend.closeCalls);
        // Idempotent second close.
        bridge.close();
        assertEquals(1, backend.closeCalls);
    }

    @Test public void closePromotesFatalErrorOverRuntimeExceptionAndClosesOwnedSession() {
        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, true);
        Registration first = bridge.bindInternal("first", null, new LumenSurfaceOptions(), null, dummySource(), null);
        FakeBoundSurface firstHandle = backend.lastBinding;
        Registration second = bridge.bindInternal("second", null, new LumenSurfaceOptions(), null, dummySource(), null);
        FakeBoundSurface secondHandle = backend.lastBinding;

        // LIFO close: second throws RuntimeException, first throws LinkageError -> LinkageError must win and session still closes.
        secondHandle.failClose = new IllegalStateException("non-fatal");
        firstHandle.failClose = new LinkageError("fatal-close");
        try {
            bridge.close();
            fail("fatal Error must be promoted");
        } catch (LinkageError expected) {
            assertEquals("fatal-close", expected.getMessage());
            assertEquals(1, expected.getSuppressed().length);
            assertEquals("non-fatal", expected.getSuppressed()[0].getMessage());
        }
        assertTrue(bridge.isClosed());
        assertEquals(Registration.Status.CLOSED, first.status());
        assertEquals(Registration.Status.CLOSED, second.status());
        assertEquals("owned session still closes even when registrations fail", 1, backend.closeCalls);
    }

    @Test public void wrongThreadAndNullPublicArgumentsAreRejected() throws Exception {
        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        final LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, false);
        try {
            bridge.bindSource(null, new LumenSurfaceOptions(), dummySource());
            fail("null view rejected");
        } catch (NullPointerException expected) {
            assertEquals("view", expected.getMessage());
        }
        try {
            bridge.bind(null, new LumenSurfaceOptions(), null, new LumenSurfaceEnhancements());
            fail("null view rejected");
        } catch (NullPointerException expected) {
            assertEquals("view", expected.getMessage());
        }

        final AtomicReference<Throwable> offThread = new AtomicReference<Throwable>();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    bridge.isClosed();
                } catch (Throwable failure) {
                    offThread.set(failure);
                }
            }
        });
        worker.start();
        worker.join();
        assertTrue(offThread.get() instanceof IllegalStateException);
        assertFalse(bridge.isClosed());
        bridge.close();
    }

    @Test public void enhancementFailureAfterOptionsBackgroundSwapDoesNotFalseTriggerLost() {
        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, false);
        LumenSurfaceOptions initial = new LumenSurfaceOptions();
        LumenSurfaceEnhancements enh = new LumenSurfaceEnhancements();
        Registration reg = bridge.bindInternal("surface", null, initial, null, dummySource(), enh);

        LumenSurfaceOptions second = LumenSurfacePresets.staticPanel();
        LumenSurfaceEnhancements enh2 = enh.copy(
                enh.getGeometry(),
                enh.getProgressiveBlur(),
                enh.getPress(),
                new LumenSurfaceLightOptions(true, 215f, 0.65f, 1f, 0.8f, 18f, 2f, true, 0.25f, 120L),
                enh.getMaterial(),
                enh.getQuality(),
                enh.getDebug());
        backend.swapBackgroundOnUpdate = true;
        backend.lastBinding.failUpdateEnhancements = new IllegalStateException("enh-boom");
        try {
            reg.update(second, enh2);
            fail("enhancement update failure must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("enh-boom", expected.getMessage());
        }
        assertEquals("installed background must have refreshed before updateEnhancements threw",
                Registration.Status.BOUND, reg.status());

        backend.lastBinding.failUpdateEnhancements = null;
        assertEquals(UpdateResult.UPDATED, reg.refresh());
        assertEquals(Registration.Status.BOUND, reg.status());
        bridge.close();
    }

    @Test public void accumulatePromotesFatalErrorOverNonFatalErrorAndCloseClearsTargets() throws Exception {
        AssertionError nonFatal = new AssertionError("assertion");
        LinkageError fatal = new LinkageError("fatal");
        Throwable combined = LumenSurfaceBridge.accumulate(nonFatal, fatal);
        assertSame("fatal Error must be promoted over non-fatal AssertionError", fatal, combined);
        assertEquals(1, combined.getSuppressed().length);
        assertSame(nonFatal, combined.getSuppressed()[0]);
        assertSame(nonFatal, LumenSurfaceBridge.accumulate(nonFatal, nonFatal));

        BindingScope scope = boundScope();
        FakeSurfaceBackend backend = new FakeSurfaceBackend();
        LumenSurfaceBridge bridge = new LumenSurfaceBridge(scope, backend, false);
        Registration reg = bridge.bindInternal("s", null, new LumenSurfaceOptions(), null, dummySource(), null);
        reg.close();
        java.lang.reflect.Field csField = Registration.class.getDeclaredField("contentSource");
        csField.setAccessible(true);
        assertNull("closing registration must release contentSource reference", csField.get(reg));
        bridge.close();
    }

    @Test public void constructorEnforcesMainThreadAndClosesOwnedSessionOnFailure() throws Exception {
        final Thread main = Thread.currentThread();
        LumenPrismBridge.ThreadChecker mainOnly = new LumenPrismBridge.ThreadChecker() {
            @Override public void check() {
                if (Thread.currentThread() != main) {
                    throw new IllegalStateException("LumenSurfaceBridge requires the main thread");
                }
            }
        };

        // 1. Off-thread construction fails and closes owned session when ownsSession == true.
        final BindingScope scope = boundScope();
        final FakeSurfaceBackend ownedBackend = new FakeSurfaceBackend();
        final FakeSurfaceBackend sharedBackend = new FakeSurfaceBackend();
        final AtomicReference<Throwable> ownedFailure = new AtomicReference<Throwable>();
        final AtomicReference<Throwable> sharedFailure = new AtomicReference<Throwable>();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    new LumenSurfaceBridge(scope, ownedBackend, true, mainOnly);
                } catch (Throwable t) {
                    ownedFailure.set(t);
                }
                try {
                    new LumenSurfaceBridge(scope, sharedBackend, false, mainOnly);
                } catch (Throwable t) {
                    sharedFailure.set(t);
                }
            }
        });
        worker.start();
        worker.join();
        assertTrue(ownedFailure.get() instanceof IllegalStateException);
        assertEquals("owned session must close when constructor thread check fails", 1, ownedBackend.closeCalls);
        assertTrue(sharedFailure.get() instanceof IllegalStateException);
        assertEquals("shared session must not close when constructor thread check fails", 0, sharedBackend.closeCalls);

        // 2. Closed scope during construction closes owned session; shared session stays open.
        BindingScope closedScope = boundScope();
        closedScope.close();
        FakeSurfaceBackend ownedClosedScope = new FakeSurfaceBackend();
        try {
            new LumenSurfaceBridge(closedScope, ownedClosedScope, true, mainOnly);
            fail("closed scope must reject construction");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals(1, ownedClosedScope.closeCalls);

        FakeSurfaceBackend sharedClosedScope = new FakeSurfaceBackend();
        try {
            new LumenSurfaceBridge(closedScope, sharedClosedScope, false, mainOnly);
            fail("closed scope must reject construction");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals(0, sharedClosedScope.closeCalls);

        // 3. Fatal Error thrown by owned session close during rollback promotes over construction RuntimeException.
        FakeSurfaceBackend fatalCloseBackend = new FakeSurfaceBackend();
        final LinkageError fatal = new LinkageError("close-fatal");
        fatalCloseBackend.failClose = fatal;
        try {
            new LumenSurfaceBridge(closedScope, fatalCloseBackend, true, mainOnly);
            fail("fatal rollback Error must be promoted");
        } catch (LinkageError caught) {
            assertSame(fatal, caught);
            assertEquals(1, caught.getSuppressed().length);
            assertTrue(caught.getSuppressed()[0] instanceof IllegalStateException);
        }
        assertEquals(1, fatalCloseBackend.closeCalls);

        // 4. Null scope closes owned session on construction failure.
        FakeSurfaceBackend nullScopeOwned = new FakeSurfaceBackend();
        try {
            new LumenSurfaceBridge(null, nullScopeOwned, true, mainOnly);
            fail("null scope must fail");
        } catch (NullPointerException expected) {
            assertEquals("scope", expected.getMessage());
        }
        assertEquals(1, nullScopeOwned.closeCalls);
        scope.close();
    }

    private static final class FakeSurfaceBackend implements LumenSurfaceBridge.SurfaceBackend {
        boolean closed;
        boolean attached = true;
        boolean swapBackgroundOnUpdate;
        int bindViewCalls;
        int bindSourceCalls;
        int closeCalls;
        Throwable failBind;
        Throwable failClose;
        Object currentBackground = new Object();
        LumenContentSource lastSource;
        LumenSurfaceOptions lastOptions;
        LumenSurfaceEnhancements lastEnhancements;
        FakeBoundSurface lastBinding;

        @Override public boolean isClosed() { return closed; }
        @Override public void pause() { }
        @Override public void resume() { }
        @Override public void close() {
            closed = true;
            closeCalls++;
            if (failClose instanceof RuntimeException) throw (RuntimeException) failClose;
            if (failClose instanceof Error) throw (Error) failClose;
        }

        @Override public LumenSurfaceBridge.BoundSurface bindView(View view, LumenSurfaceOptions options, View source,
                LumenSurfaceEnhancements enhancements) {
            throwIfConfigured();
            bindViewCalls++;
            return finishBind(options, null, enhancements);
        }

        @Override public LumenSurfaceBridge.BoundSurface bindSource(View view, LumenSurfaceOptions options,
                LumenContentSource source, LumenSurfaceEnhancements enhancements) {
            throwIfConfigured();
            bindSourceCalls++;
            return finishBind(options, source, enhancements);
        }

        private LumenSurfaceBridge.BoundSurface finishBind(LumenSurfaceOptions options, LumenContentSource source,
                LumenSurfaceEnhancements enhancements) {
            lastOptions = options;
            lastSource = source;
            lastEnhancements = enhancements;
            currentBackground = new Object();
            lastBinding = new FakeBoundSurface(this);
            return lastBinding;
        }

        private void throwIfConfigured() {
            if (failBind instanceof RuntimeException) throw (RuntimeException) failBind;
            if (failBind instanceof Error) throw (Error) failBind;
        }

        @Override public Object backgroundOf(View view) { return currentBackground; }
        @Override public boolean isAttached(View view) { return attached; }
    }

    private static final class FakeBoundSurface implements LumenSurfaceBridge.BoundSurface {
        private final FakeSurfaceBackend backend;
        boolean bound = true;
        boolean closed;
        int optionUpdates;
        int enhancementUpdates;
        Throwable failUpdateEnhancements;
        Throwable failClose;

        FakeBoundSurface(FakeSurfaceBackend backend) { this.backend = backend; }

        @Override public boolean isBound() { return bound && !closed; }
        @Override public void update(LumenSurfaceOptions options) {
            optionUpdates++;
            if (backend.swapBackgroundOnUpdate) backend.currentBackground = new Object();
        }
        @Override public void updateEnhancements(LumenSurfaceEnhancements enhancements) {
            enhancementUpdates++;
            if (failUpdateEnhancements instanceof RuntimeException) throw (RuntimeException) failUpdateEnhancements;
            if (failUpdateEnhancements instanceof Error) throw (Error) failUpdateEnhancements;
        }
        @Override public void close() {
            closed = true;
            bound = false;
            if (failClose instanceof RuntimeException) throw (RuntimeException) failClose;
            if (failClose instanceof Error) throw (Error) failClose;
        }
    }
}
