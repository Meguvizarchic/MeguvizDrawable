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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.lumen.coacervation.engine.host.LumenPrismOptions;
import com.lumen.coacervation.engine.model.LumenPalette;

import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.lumen.LumenPrismBridge.Registration;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** Pure-JVM contract tests for {@link LumenPrismBridge} managed adapter and one-shot static factories. */
public final class LumenPrismBridgeTest {
    private static final BindingEnvironment ENV = new BindingEnvironment(1, 0);
    private static final LumenPalette PALETTE_A = new LumenPalette(1, 2, 3, 4, 5, 6, 7, 8, 9);
    private static final LumenPalette PALETTE_B = new LumenPalette(9, 8, 7, 6, 5, 4, 3, 2, 1);

    private static BindingScope boundScope() {
        BindingScope scope = new BindingScope(1);
        scope.bind(ENV);
        return scope;
    }

    private static LumenPrismBridge.ThreadChecker mainThreadChecker() {
        final Thread main = Thread.currentThread();
        return new LumenPrismBridge.ThreadChecker() {
            @Override public void check() {
                if (Thread.currentThread() != main) {
                    throw new IllegalStateException("LumenPrismBridge requires the main thread");
                }
            }
        };
    }

    @Test public void managedAdapterUpdatesIdempotentlyHandlesEnabledToggleHostLossAndScopeClose() {
        BindingScope scope = boundScope();
        FakePrismBackend backend = new FakePrismBackend();
        LumenPrismBridge bridge = LumenPrismBridge.attachForTest(scope, backend, false, mainThreadChecker());
        LumenPrismOptions initial = new LumenPrismOptions();

        Registration reg = bridge.bindInternal("prism", null, PALETTE_A, initial, null);
        assertEquals("prism", reg.key());
        assertTrue(reg.isOwned());
        assertFalse(reg.isClosed());
        assertSame(initial, reg.options());
        assertSame(PALETTE_A, reg.palette());

        // Equal options and equal palette are idempotent no-ops.
        assertFalse(reg.update(new LumenPrismOptions()));
        assertFalse(reg.updatePalette(new LumenPalette(1, 2, 3, 4, 5, 6, 7, 8, 9)));
        assertEquals(0, backend.lastPrism.optionUpdates);
        assertEquals(0, backend.lastPrism.paletteUpdates);

        // Distinct options (including enabled toggle swapping View background) keep ownership intact.
        LumenPrismOptions disabled = new LumenPrismOptions(
                false, initial.getCornerRadiusDp(), initial.getBlur(), initial.getLens(),
                initial.getSurface(), initial.getHighlight(), initial.getInnerShadow(),
                initial.getPress(), initial.getShadow(), initial.getReduceTransparency(),
                initial.getReduceMotion(), initial.getFallbackOnLowRamDevice(),
                initial.getFallbackOnPowerSave());
        backend.swapBackgroundOnUpdate = true;
        assertTrue(reg.update(disabled));
        assertEquals(1, backend.lastPrism.optionUpdates);
        assertTrue("background swap caused by Lumen update must preserve ownership", reg.isOwned());

        assertTrue(reg.updatePalette(PALETTE_B));
        assertEquals(1, backend.lastPrism.paletteUpdates);
        reg.notifyPositionChanged();
        reg.setMaterialOpacity(0.5f);
        assertEquals(1, backend.lastPrism.positionNotifications);
        assertEquals(0.5f, backend.lastPrism.lastOpacity, 0f);

        // Host background replacement relinquishes ownership without overwriting.
        backend.currentBackground = new Object();
        assertFalse(reg.isOwned());
        assertTrue(backend.lastPrism.closed);
        assertFalse(reg.update(initial));
        assertFalse(reg.updatePalette(PALETTE_A));

        scope.close();
        assertTrue(bridge.isClosed());
        assertTrue(reg.isClosed());
        assertEquals("shared session is not closed", 0, backend.closeSessionCalls);
    }

    @Test public void oneShotBindFollowsScopeLifetimeAndRollsBackOnFailure() {
        BindingScope scope = boundScope();
        FakePrismBackend backend = new FakePrismBackend();
        LumenPrismBridge.ThreadChecker checker = mainThreadChecker();

        backend.failCreate = new IllegalStateException("prism-create-boom");
        try {
            LumenPrismBridge.bindOneShot(scope, "pill", null, PALETTE_A, new LumenPrismOptions(), null, backend, checker);
            fail("creation failure must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("prism-create-boom", expected.getMessage());
        }

        // Claim was rolled back cleanly, so binding the same key succeeds.
        backend.failCreate = null;
        Registration reg = LumenPrismBridge.bindOneShot(
                scope, "pill", null, PALETTE_A, new LumenPrismOptions(), null, backend, checker);
        assertTrue(reg.isOwned());
        assertEquals(1, backend.createCalls);

        // Idempotent close + scope close safety.
        reg.close();
        assertTrue(reg.isClosed());
        assertEquals(1, backend.lastPrism.closeCalls);
        reg.close();
        assertEquals(1, backend.lastPrism.closeCalls);
        scope.close();
        assertEquals(1, backend.lastPrism.closeCalls);
    }

    @Test public void closePromotesFatalErrorOverRuntimeExceptionAndClosesOwnedSession() {
        BindingScope scope = boundScope();
        FakePrismBackend backend = new FakePrismBackend();
        LumenPrismBridge bridge = LumenPrismBridge.attachForTest(scope, backend, true, mainThreadChecker());

        Registration first = bridge.bindInternal("first", null, PALETTE_A, new LumenPrismOptions(), null);
        FakeBoundPrism firstHandle = backend.lastPrism;
        Registration second = bridge.bindInternal("second", null, PALETTE_A, new LumenPrismOptions(), null);
        FakeBoundPrism secondHandle = backend.lastPrism;

        secondHandle.failClose = new IllegalStateException("non-fatal-prism");
        firstHandle.failClose = new LinkageError("fatal-prism");
        try {
            bridge.close();
            fail("fatal Error must be promoted over RuntimeException");
        } catch (LinkageError expected) {
            assertEquals("fatal-prism", expected.getMessage());
            assertEquals(1, expected.getSuppressed().length);
            assertEquals("non-fatal-prism", expected.getSuppressed()[0].getMessage());
        }
        assertTrue(bridge.isClosed());
        assertTrue(first.isClosed());
        assertTrue(second.isClosed());
        assertEquals("owned session still closes after registration failures", 1, backend.closeSessionCalls);
        // Second close is strictly idempotent.
        bridge.close();
        assertEquals(1, backend.closeSessionCalls);
    }

    @Test public void closePromotesFatalErrorOverNonFatalAssertionError() {
        BindingScope scope = boundScope();
        FakePrismBackend backend = new FakePrismBackend();
        LumenPrismBridge bridge = LumenPrismBridge.attachForTest(scope, backend, false, mainThreadChecker());

        bridge.bindInternal("first", null, PALETTE_A, new LumenPrismOptions(), null);
        FakeBoundPrism firstHandle = backend.lastPrism;
        bridge.bindInternal("second", null, PALETTE_A, new LumenPrismOptions(), null);
        FakeBoundPrism secondHandle = backend.lastPrism;

        secondHandle.failClose = new AssertionError("non-fatal-error");
        firstHandle.failClose = new LinkageError("fatal-linkage");
        try {
            bridge.close();
            fail("fatal LinkageError must be promoted over non-fatal AssertionError");
        } catch (LinkageError expected) {
            assertEquals("fatal-linkage", expected.getMessage());
            assertEquals(1, expected.getSuppressed().length);
            assertEquals("non-fatal-error", expected.getSuppressed()[0].getMessage());
        }
    }

    @Test public void strictMainThreadCheckRejectsBackgroundCallsAndNullArgsAreRejected() throws Exception {
        BindingScope scope = boundScope();
        FakePrismBackend backend = new FakePrismBackend();
        final LumenPrismBridge bridge = LumenPrismBridge.attachForTest(scope, backend, false, mainThreadChecker());
        final Registration reg = bridge.bindInternal("bar", null, PALETTE_A, new LumenPrismOptions(), null);

        try {
            bridge.bind(null, PALETTE_A, new LumenPrismOptions(), null);
            fail("null view must fail");
        } catch (NullPointerException expected) {
            assertEquals("view", expected.getMessage());
        }
        try {
            LumenPrismBridge.attach(scope, null, true);
            fail("owned null session must fail");
        } catch (NullPointerException expected) {
            assertEquals("session", expected.getMessage());
        }

        final AtomicReference<Throwable> bindError = new AtomicReference<Throwable>();
        final AtomicReference<Throwable> updateError = new AtomicReference<Throwable>();
        final AtomicReference<Throwable> closeError = new AtomicReference<Throwable>();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                try { bridge.isClosed(); } catch (Throwable t) { bindError.set(t); }
                try { reg.update(new LumenPrismOptions()); } catch (Throwable t) { updateError.set(t); }
                try { reg.close(); } catch (Throwable t) { closeError.set(t); }
            }
        });
        worker.start();
        worker.join();
        assertTrue(bindError.get() instanceof IllegalStateException);
        assertTrue(updateError.get() instanceof IllegalStateException);
        assertTrue(closeError.get() instanceof IllegalStateException);
        assertFalse(reg.isClosed());
        bridge.close();
    }

    @Test public void constructorFailureClosesOwnedSessionOnly() throws Exception {
        BindingScope closedScope = boundScope();
        closedScope.close();
        FakePrismBackend owned = new FakePrismBackend();
        try {
            LumenPrismBridge.attachForTest(closedScope, owned, true, mainThreadChecker());
            fail("closed scope must fail");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals("owned session must close on construction failure", 1, owned.closeSessionCalls);

        FakePrismBackend shared = new FakePrismBackend();
        try {
            LumenPrismBridge.attachForTest(closedScope, shared, false, mainThreadChecker());
            fail("closed scope must fail");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals("shared session must stay open on construction failure", 0, shared.closeSessionCalls);
    }

    private static final class FakePrismBackend implements LumenPrismBridge.PrismBackend {
        boolean sessionClosed;
        boolean swapBackgroundOnUpdate;
        int createCalls;
        int closeSessionCalls;
        Throwable failCreate;
        Object currentBackground = new Object();
        FakeBoundPrism lastPrism;

        @Override public boolean isSessionClosed() { return sessionClosed; }
        @Override public void closeSession() { sessionClosed = true; closeSessionCalls++; }

        @Override public LumenPrismBridge.BoundPrism create(android.view.View view, LumenPalette palette,
                LumenPrismOptions options, android.view.View source) {
            if (failCreate instanceof RuntimeException) throw (RuntimeException) failCreate;
            if (failCreate instanceof Error) throw (Error) failCreate;
            createCalls++;
            currentBackground = new Object();
            lastPrism = new FakeBoundPrism(this);
            return lastPrism;
        }

        @Override public Object backgroundOf(android.view.View view) { return currentBackground; }
    }

    private static final class FakeBoundPrism implements LumenPrismBridge.BoundPrism {
        private final FakePrismBackend backend;
        boolean closed;
        int optionUpdates;
        int paletteUpdates;
        int positionNotifications;
        int closeCalls;
        float lastOpacity = 1f;
        Throwable failClose;

        FakeBoundPrism(FakePrismBackend backend) { this.backend = backend; }

        @Override public boolean isClosed() { return closed; }
        @Override public void update(LumenPrismOptions options) {
            optionUpdates++;
            if (backend.swapBackgroundOnUpdate) backend.currentBackground = new Object();
        }
        @Override public void updatePalette(LumenPalette palette) { paletteUpdates++; }
        @Override public void notifyPositionChanged() { positionNotifications++; }
        @Override public void setMaterialOpacity(float opacity) { lastOpacity = opacity; }
        @Override public void close() {
            closed = true;
            closeCalls++;
            if (failClose instanceof RuntimeException) throw (RuntimeException) failClose;
            if (failClose instanceof Error) throw (Error) failClose;
        }
    }
}
