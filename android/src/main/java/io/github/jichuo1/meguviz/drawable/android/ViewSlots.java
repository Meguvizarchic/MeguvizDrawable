// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.android;

import android.annotation.TargetApi;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;

import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;

/**
 * Host adapters that expose View drawable properties as {@link SlotBinding}
 * slots. Use them from the View's thread. Reading a slot returns the View's
 * current drawable, which is how a binding detects that business code replaced
 * it; writing goes through the public setters, so the platform still attaches
 * its callback to the new drawable and detaches it from the old one.
 */
public final class ViewSlots {
    /**
     * What happens to the View's padding when the background is written.
     * {@code View.setBackground} copies the drawable's padding into the View and
     * resets it to the initial XML values when the background is cleared.
     */
    public enum PaddingPolicy {
        /** Padding the host had before the write is restored; the library never owns padding. */
        PRESERVE_HOST,
        /** The platform behavior is kept: the library's drawable decides the padding. */
        ADOPT_DRAWABLE
    }

    private ViewSlots() {}

    /**
     * Returns a {@link SlotBinding.Slot} backed by {@code view}'s background property using
     * {@link PaddingPolicy#PRESERVE_HOST}.
     *
     * @param view target View; must be accessed on its owner (main) thread
     * @throws NullPointerException if {@code view} is null
     */
    public static SlotBinding.Slot<Drawable> background(View view) {
        return background(view, PaddingPolicy.PRESERVE_HOST);
    }

    /**
     * Returns a {@link SlotBinding.Slot} backed by {@code view}'s background property.
     *
     * <p>With {@link PaddingPolicy#PRESERVE_HOST}, writes preserve both absolute and RTL relative
     * padding families (delegating to {@link #setBackgroundPreservingPadding(View, Drawable)}).
     * Never store the returned slot or its {@link SlotBinding} as a value in a
     * {@code WeakHashMap<View, ...>} keyed by {@code view}; register it on a {@code BindingScope}
     * instead so teardown clears the reference cleanly.</p>
     *
     * @param view target View; must be accessed on its owner (main) thread
     * @param policy how to handle the View's existing padding when writing the background
     * @throws NullPointerException if {@code view} or {@code policy} is null
     */
    public static SlotBinding.Slot<Drawable> background(View view, PaddingPolicy policy) {
        if (view == null) throw new NullPointerException("view");
        if (policy == null) throw new NullPointerException("policy");
        return new BackgroundSlot(view, policy == PaddingPolicy.PRESERVE_HOST);
    }

    /**
     * One-shot fast path that installs {@code background} on {@code view} while preserving the
     * View's existing padding (avoiding hand-written {@code getPaddingLeft/Right} +
     * {@code setPadding} calls that break RTL {@code paddingStart/End}).
     *
     * <p>Restores with the setter family the host originally used (relative or absolute) and skips
     * the restore when {@code setBackground} left the padding unchanged. Use {@link #background}
     * with a {@link SlotBinding} instead when you also need host-replacement detection or automatic
     * scoped cleanup.</p>
     *
     * @param view target View; call on the View's owner (main) thread
     * @param background drawable to install, or {@code null} to clear the background
     * @throws NullPointerException if {@code view} is null
     */
    public static void setBackgroundPreservingPadding(View view, Drawable background) {
        if (view == null) throw new NullPointerException("view");
        // Restore with the setter family the host used, so that absolute padding
        // is not turned into relative padding (which flips under RTL) or vice versa.
        boolean relative = view.isPaddingRelative();
        int before = relative ? view.getPaddingStart() : view.getPaddingLeft();
        int top = view.getPaddingTop();
        int after = relative ? view.getPaddingEnd() : view.getPaddingRight();
        int bottom = view.getPaddingBottom();
        view.setBackground(background);
        int nowBefore = relative ? view.getPaddingStart() : view.getPaddingLeft();
        int nowAfter = relative ? view.getPaddingEnd() : view.getPaddingRight();
        if (before != nowBefore || top != view.getPaddingTop() || after != nowAfter
                || bottom != view.getPaddingBottom() || relative != view.isPaddingRelative()) {
            if (relative) view.setPaddingRelative(before, top, after, bottom);
            else view.setPadding(before, top, after, bottom);
        }
    }

    /**
     * Returns a {@link SlotBinding.Slot} backed by {@code view}'s foreground property without
     * modifying View padding. Requires API 23; earlier platforms have no public foreground property.
     *
     * @param view target View; call on the View's owner (main) thread
     * @throws NullPointerException if {@code view} is null
     * @throws UnsupportedOperationException on platforms below API 23
     */
    public static SlotBinding.Slot<Drawable> foreground(View view) {
        if (view == null) throw new NullPointerException("view");
        if (Build.VERSION.SDK_INT < 23) throw new UnsupportedOperationException("foreground requires API 23");
        return new ForegroundSlot(view);
    }

    private static final class BackgroundSlot implements SlotBinding.Slot<Drawable> {
        private final View view;
        private final boolean preservePadding;

        BackgroundSlot(View view, boolean preservePadding) {
            this.view = view;
            this.preservePadding = preservePadding;
        }

        @Override public Drawable get() { return view.getBackground(); }

        @Override public void set(Drawable value) {
            if (!preservePadding) {
                view.setBackground(value);
                return;
            }
            setBackgroundPreservingPadding(view, value);
        }
    }

    @TargetApi(23)
    private static final class ForegroundSlot implements SlotBinding.Slot<Drawable> {
        private final View view;

        ForegroundSlot(View view) { this.view = view; }

        @Override public Drawable get() { return view.getForeground(); }
        @Override public void set(Drawable value) { view.setForeground(value); }
    }
}
