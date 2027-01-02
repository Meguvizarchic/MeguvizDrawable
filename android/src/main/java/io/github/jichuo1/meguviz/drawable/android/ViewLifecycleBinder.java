// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.view.View;

import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;

/**
 * Maps a View's attach state onto a {@link BindingScope}: detaching suspends
 * the scope (slots stay installed, in-flight results become stale) and
 * attaching resumes it with the environment the host reports at that moment.
 * Closing the scope removes only this binder's listener from the View.
 */
public final class ViewLifecycleBinder implements View.OnAttachStateChangeListener, BindingScope.Releasable {
    /** Supplies the resource and registry revisions valid at reconnect. */
    public interface EnvironmentSource {
        BindingEnvironment current();
    }

    private View view;
    private BindingScope scope;
    private EnvironmentSource source;
    private boolean released;

    private ViewLifecycleBinder(View view, BindingScope scope, EnvironmentSource source) {
        this.view = view;
        this.scope = scope;
        this.source = source;
    }

    /**
     * Registers the binder with the scope; the scope must already be bound (or
     * suspended). If the View is currently attached while the scope is
     * suspended, the scope is resumed immediately.
     */
    public static ViewLifecycleBinder attach(View view, BindingScope scope, EnvironmentSource source) {
        if (view == null) throw new NullPointerException("view");
        if (scope == null) throw new NullPointerException("scope");
        if (source == null) throw new NullPointerException("source");
        BindingScope.State state = scope.state();
        if (state == BindingScope.State.CREATED) throw new IllegalStateException("bind the scope first");
        if (state == BindingScope.State.CLOSED) throw new IllegalStateException("scope is closed");
        // Resume before registering so a failing EnvironmentSource leaves neither the View nor
        // the scope with a half-open binder attached.
        if (view.isAttachedToWindow() && state == BindingScope.State.SUSPENDED) {
            scope.resume(source.current());
        }
        ViewLifecycleBinder binder = new ViewLifecycleBinder(view, scope, source);
        scope.own(binder);
        try {
            view.addOnAttachStateChangeListener(binder);
        } catch (RuntimeException failure) {
            binder.release();
            throw failure;
        } catch (Error failure) {
            binder.release();
            throw failure;
        }
        return binder;
    }

    @Override public void onViewAttachedToWindow(View ignored) {
        if (!released) reconnect();
    }

    @Override public void onViewDetachedFromWindow(View ignored) {
        BindingScope targetScope = scope;
        if (!released && targetScope != null) targetScope.suspend();
    }

    /** Asks the host for an environment only when there is a suspension to end. */
    private void reconnect() {
        BindingScope targetScope = scope;
        EnvironmentSource envSource = source;
        if (targetScope != null && envSource != null && targetScope.state() == BindingScope.State.SUSPENDED) {
            targetScope.resume(envSource.current());
        }
    }

    @Override public void release() {
        if (released) return;
        released = true;
        View target = view;
        view = null;
        scope = null;
        source = null;
        if (target != null) target.removeOnAttachStateChangeListener(this);
    }
}
