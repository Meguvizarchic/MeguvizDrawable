// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.lumen;

import android.os.Looper;

import io.github.jichuo1.meguviz.drawable.binding.BindingScope;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Shared thread checks, scope-release hooks, rollback helpers, and LIFO teardown logic used by
 * {@link LumenSurfaceBridge} and {@link LumenPrismBridge}.
 */
final class LumenBridgeSupport {
    private LumenBridgeSupport() { }

    static final LumenPrismBridge.ThreadChecker SURFACE_MAIN_THREAD = mainThreadChecker("LumenSurfaceBridge");
    static final LumenPrismBridge.ThreadChecker PRISM_MAIN_THREAD = mainThreadChecker("LumenPrismBridge");
    static final LumenPrismBridge.ThreadChecker NO_OP_THREAD_CHECKER = new LumenPrismBridge.ThreadChecker() {
        @Override public void check() { }
    };

    private static LumenPrismBridge.ThreadChecker mainThreadChecker(final String bridgeName) {
        return new LumenPrismBridge.ThreadChecker() {
            @Override public void check() {
                Looper main = Looper.getMainLooper();
                Thread current = Thread.currentThread();
                if (main == null || current != main.getThread()) {
                    throw new IllegalStateException(
                            bridgeName + " requires the main thread (called on " + current.getName() + ")");
                }
            }
        };
    }

    static void checkOwnerThread(LumenPrismBridge.ThreadChecker threadChecker, Thread owner, String ownerName) {
        threadChecker.check();
        Thread current = Thread.currentThread();
        if (current != owner) {
            throw new IllegalStateException(
                    ownerName + " called on wrong owner thread: expected " + owner.getName()
                            + ", got " + current.getName());
        }
    }

    static boolean isFatal(Throwable error) {
        return error instanceof VirtualMachineError
                || error instanceof ThreadDeath
                || error instanceof LinkageError;
    }

    static Throwable accumulate(Throwable first, Throwable next) {
        if (first == null) return next;
        if (next == first) return first;
        if ((next instanceof Error && !(first instanceof Error))
                || (isFatal(next) && !isFatal(first))) {
            next.addSuppressed(first);
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    static void rethrowIfPresent(Throwable failure) {
        if (failure instanceof Error) throw (Error) failure;
        if (failure != null) throw (RuntimeException) failure;
    }

    static RuntimeException rollback(Runnable cleanup, RuntimeException primary) {
        if (cleanup == null) return primary;
        Throwable failure = primary;
        try {
            cleanup.run();
        } catch (RuntimeException secondary) {
            failure = accumulate(failure, secondary);
        } catch (Error secondary) {
            failure = accumulate(failure, secondary);
        }
        if (failure instanceof Error) throw (Error) failure;
        return (RuntimeException) failure;
    }

    static Error rollbackError(Runnable cleanup, Error primary) {
        if (cleanup == null) return primary;
        Throwable failure = primary;
        try {
            cleanup.run();
        } catch (RuntimeException secondary) {
            failure = accumulate(failure, secondary);
        } catch (Error secondary) {
            failure = accumulate(failure, secondary);
        }
        return (Error) failure;
    }

    static <T> void closeBridge(List<T> registrations, Consumer<T> closeRegistration,
            boolean ownsSession, Runnable closeSession) {
        Throwable failure = null;
        if (!registrations.isEmpty()) {
            List<T> pending = new ArrayList<T>(registrations);
            registrations.clear();
            for (int i = pending.size() - 1; i >= 0; i--) {
                try {
                    closeRegistration.accept(pending.get(i));
                } catch (RuntimeException error) {
                    failure = accumulate(failure, error);
                } catch (Error error) {
                    failure = accumulate(failure, error);
                }
            }
        }
        if (ownsSession) {
            try {
                closeSession.run();
            } catch (RuntimeException error) {
                failure = accumulate(failure, error);
            } catch (Error error) {
                failure = accumulate(failure, error);
            }
        }
        rethrowIfPresent(failure);
    }

    static void closeRegistration(Runnable releaseHandle, BindingScope.Claim claim, Runnable onFinally) {
        Throwable failure = null;
        try {
            releaseHandle.run();
        } catch (RuntimeException error) {
            failure = error;
        } catch (Error error) {
            failure = error;
        }
        try {
            claim.close();
        } catch (RuntimeException error) {
            failure = accumulate(failure, error);
        } catch (Error error) {
            failure = accumulate(failure, error);
        } finally {
            onFinally.run();
        }
        rethrowIfPresent(failure);
    }

    static final class DetachableCloser implements BindingScope.Releasable {
        private Runnable closeAction;

        DetachableCloser(Runnable closeAction) { this.closeAction = closeAction; }

        void detach() { closeAction = null; }

        @Override public void release() {
            Runnable target = closeAction;
            closeAction = null;
            if (target != null) target.run();
        }
    }
}
