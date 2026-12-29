// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.ui.test

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.LayoutMetrics
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import io.github.jichuo1.meguviz.drawable.ui.RecipeBackground
import io.github.jichuo1.meguviz.drawable.ui.RecipeForeground
import io.github.jichuo1.meguviz.drawable.ui.bindRecipeBackground
import io.github.jichuo1.meguviz.drawable.ui.bindRecipeForeground
import io.github.jichuo1.meguviz.ui.ComponentType
import io.github.jichuo1.meguviz.ui.CreationEnvironment
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.ViewKey
import io.github.jichuo1.meguviz.ui.ViewRef
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The adapter on a real MeguvizUI session: real scheduler, real property registry, a live View.
 * Session operations run on the main thread; the test thread waits for frames between them.
 */
internal class UiContract(private val instrumentation: Instrumentation) {
    private var checks = 0
    private lateinit var activity: UiHostActivity

    fun run(): Int {
        val intent = Intent(instrumentation.targetContext, UiHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as UiHostActivity
        try {
            writesThroughTheScheduler()
            skipsEqualRecipesAndKeepsDrawables()
            hostReplacementIsNotOverwritten()
            reclaimWithTheLastSubmittedRecipe()
            densityChangeRebuildsAnEqualRecipe()
            propertyConflictsAreRefused()
            releaseAndRebindClose()
            sessionCloseClearsTheBackground()
            foregroundWritesSkipsCoexistsWithBackgroundAndCloses()
        } finally {
            main { activity.finish() }
        }
        return checks
    }

    private fun recipe(color: Int) =
        DrawingRecipe(ShapeSpec.rectangle(), FillSpec.solid(color), null, LayoutMetrics.unspecified())

    private class Fixture(val session: UiSession, val view: View, val ref: ViewRef<View>)

    private fun fixture(): Fixture = main {
        val session = UiSession(CreationEnvironment(activity))
        val parent = FrameLayout(activity)
        activity.addContentView(parent, ViewGroup.LayoutParams(100, 100))
        val view = View(activity)
        parent.addView(view, FrameLayout.LayoutParams(80, 80))
        Fixture(session, view, session.borrow(view, ViewKey("subject"), ComponentType("view", View::class.java)))
    }

    private fun drawnRecipe(view: View): DrawingRecipe? = main { (view.background as? RecipeDrawable)?.recipe() }

    private fun background(view: View): Drawable? = main { view.background }

    private fun submitAndSettle(background: RecipeBackground, value: DrawingRecipe) {
        main { background.submit(value) }
        awaitFrames(3)
    }

    private fun writesThroughTheScheduler() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        val first = recipe(Color.RED)
        main { background.submit(first) }
        check(background(f.view) == null, "a submission is scheduled, not written synchronously")
        awaitFrames(3)
        check(drawnRecipe(f.view) == first, "the recipe is on the View after a frame")
        check(main { background.writes == 1L && background.isOwned }, "one write, still owned")
        main { f.session.close() }
    }

    private fun skipsEqualRecipesAndKeepsDrawables() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        val installed = background(f.view)
        submitAndSettle(background, recipe(Color.RED))
        check(main { background.skips == 1L && background.writes == 1L } && background(f.view) === installed,
            "an equal recipe is skipped by the property binding")
        main { background.invalidate() }
        submitAndSettle(background, recipe(Color.RED))
        check(main { background.writes } == 2L && background(f.view) === installed,
            "after invalidate the write runs but the drawable for the same recipe and density is kept")
        submitAndSettle(background, recipe(Color.BLUE))
        check(background(f.view) !== installed && drawnRecipe(f.view) == recipe(Color.BLUE), "a different recipe installs a new drawable")
        check(main { installed!!.callback } == null, "the old drawable was detached from the View")
        main { f.session.close() }
    }

    private fun hostReplacementIsNotOverwritten() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        val business: Drawable = ColorDrawable(Color.GREEN)
        main { f.view.background = business }
        check(!main { background.isOwned }, "isOwned reports a host replacement as soon as it is asked")
        submitAndSettle(background, recipe(Color.BLUE))
        check(!main { background.isOwned } && background(f.view) === business, "a write after a host replacement leaves the host's drawable")
        submitAndSettle(background, recipe(Color.MAGENTA))
        check(background(f.view) === business, "and keeps leaving it")
        main { background.reclaim() }
        submitAndSettle(background, recipe(Color.CYAN))
        check(main { background.isOwned } && drawnRecipe(f.view) == recipe(Color.CYAN), "reclaim takes the property back on the next write")
        main { f.session.close() }
    }

    /** The common case: the caller reclaims and resubmits the recipe it already had. */
    private fun reclaimWithTheLastSubmittedRecipe() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        val business: Drawable = ColorDrawable(Color.GREEN)
        main { f.view.background = business }
        submitAndSettle(background, recipe(Color.MAGENTA))
        check(background(f.view) === business, "the write while the host owns the background leaves it alone")
        main { background.reclaim() }
        submitAndSettle(background, recipe(Color.MAGENTA))
        check(main { background.isOwned } && drawnRecipe(f.view) == recipe(Color.MAGENTA),
            "reclaim followed by the same recipe takes the property back instead of being skipped")
        main { f.session.close() }
    }

    private fun densityChangeRebuildsAnEqualRecipe() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        val installed = background(f.view)
        val metrics = main { f.view.resources.displayMetrics }
        val originalDpi = main { metrics.densityDpi }
        val originalDensity = main { metrics.density }
        try {
            // Simulates a density change the host handles without recreating the View.
            main { metrics.densityDpi = originalDpi * 2; metrics.density = originalDensity * 2 }
            submitAndSettle(background, recipe(Color.RED))
            check(main { background.writes } == 2L && background(f.view) !== installed && drawnRecipe(f.view) == recipe(Color.RED),
                "an equal recipe at a new density is written and rebuilds the drawable")
            val rebuilt = background(f.view)
            submitAndSettle(background, recipe(Color.RED))
            check(main { background.skips } == 1L && background(f.view) === rebuilt,
                "at the unchanged new density an equal recipe is skipped again")
            // Changing only float displayMetrics.density (leaving densityDpi unchanged) must also rebuild.
            main { metrics.density = originalDensity * 1.5f }
            submitAndSettle(background, recipe(Color.RED))
            check(main { background.writes } == 3L && background(f.view) !== rebuilt && drawnRecipe(f.view) == recipe(Color.RED),
                "a float-only density change rebuilds an equal recipe")
        } finally {
            main { metrics.densityDpi = originalDpi; metrics.density = originalDensity }
            main { f.session.close() }
        }
    }

    private fun propertyConflictsAreRefused() {
        val f = fixture()
        val reservation = main { f.session.reserveProperties(f.ref, setOf("background")) }
        expectFailure<IllegalStateException> { f.session.bindRecipeBackground(f.ref) }
        check(background(f.view) == null, "a refused bind writes nothing")
        main { reservation.close() }
        val background = main { f.session.bindRecipeBackground(f.ref) }
        expectFailure<IllegalStateException> { f.session.reserveProperties(f.ref, setOf("background")) }
        expectFailure<IllegalStateException> { f.session.bindRecipeBackground(f.ref) }
        main { background.close() }
        val again = main { f.session.bindRecipeBackground(f.ref) }
        check(main { again.isOwned }, "closing frees the property for a new binding")
        main { f.session.close() }
    }

    private fun releaseAndRebindClose() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        check(background(f.view) != null, "installed before the rebind")
        main { f.session.rebind(f.ref) }
        check(background(f.view) == null, "rebinding the node closes the binding and clears its background")
        expectFailure<IllegalStateException> { background.submit(recipe(Color.BLUE)) }
        val fresh = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(fresh, recipe(Color.BLUE))
        check(drawnRecipe(f.view) == recipe(Color.BLUE), "a new binding works after the rebind")
        main { f.session.release(f.ref) }
        check(background(f.view) == null, "releasing the node clears the background")
        main { f.session.close() }
    }

    private fun sessionCloseClearsTheBackground() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        val installed = background(f.view)
        main { f.session.close() }
        check(background(f.view) == null && main { installed!!.callback } == null, "closing the session clears and detaches")
        main { background.close() }
    }

    private fun foregroundWritesSkipsCoexistsWithBackgroundAndCloses() {
        val f = fixture()
        val background = main { f.session.bindRecipeBackground(f.ref) }
        val foreground = main { f.session.bindRecipeForeground(f.ref) }
        check(foreground.isSupported, "API 27+ View foreground is supported")
        expectFailure<IllegalStateException> { f.session.bindRecipeForeground(f.ref) }
        submitAndSettle(background, recipe(Color.RED))
        main { foreground.submit(recipe(Color.BLUE)) }
        awaitFrames(2)
        val firstFg = main { f.view.foreground }
        check(firstFg is RecipeDrawable && firstFg.recipe() == recipe(Color.BLUE) && main { foreground.writes } == 1L,
            "foreground installs independently alongside background")
        check(drawnRecipe(f.view) == recipe(Color.RED), "background stays intact when foreground writes")

        // Equal foreground recipe is skipped without rebuilding.
        main { foreground.submit(recipe(Color.BLUE)) }
        awaitFrames(2)
        check(main { foreground.skips } == 1L && main { f.view.foreground } === firstFg,
            "equal foreground recipe is skipped")

        // Host replacement is respected until reclaim().
        val hostFg = ColorDrawable(Color.GREEN)
        main { f.view.foreground = hostFg }
        main { foreground.submit(recipe(Color.YELLOW)) }
        awaitFrames(2)
        check(main { f.view.foreground } === hostFg && !main { foreground.isOwned },
            "foreground does not overwrite host replacement")
        main { foreground.reclaim(); foreground.submit(recipe(Color.YELLOW)) }
        awaitFrames(2)
        check(main { f.view.foreground } is RecipeDrawable && main { foreground.isOwned },
            "reclaim restores foreground ownership")

        main { f.session.close() }
        check(main { f.view.foreground } == null && background(f.view) == null,
            "closing the session clears both background and foreground")
        main { foreground.close(); background.close() }
    }

    private inline fun <reified T : Throwable> expectFailure(crossinline action: () -> Unit) {
        val failure = AtomicReference<Throwable>()
        instrumentation.runOnMainSync {
            try {
                action()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        val error = failure.get()
        if (error is T) { checks++; return }
        throw AssertionError(if (error == null) "expected ${T::class.java.simpleName}" else "unexpected $error", error)
    }

    private fun awaitFrames(count: Int) {
        repeat(count) {
            val latch = CountDownLatch(1)
            main { Choreographer.getInstance().postFrameCallback { latch.countDown() } }
            check(latch.await(5, TimeUnit.SECONDS), "frame callback delivered")
        }
        instrumentation.waitForIdleSync()
    }

    private fun <R> main(action: () -> R): R {
        val result = AtomicReference<R>()
        val failure = AtomicReference<Throwable>()
        instrumentation.runOnMainSync {
            try {
                result.set(action())
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        failure.get()?.let { throw it }
        return result.get()
    }

    private fun check(condition: Boolean, label: String) {
        checks++
        if (!condition) throw AssertionError(label)
    }
}
