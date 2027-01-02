// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.meguviz.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.jichuo1.meguviz.android.runtime.core.BoundedMailbox;
import io.github.jichuo1.meguviz.android.runtime.core.FrameDriver;
import io.github.jichuo1.meguviz.android.runtime.core.FrameScheduler;
import io.github.jichuo1.meguviz.android.runtime.core.LifecycleScope;
import io.github.jichuo1.meguviz.android.runtime.core.OwnerDispatcher;
import io.github.jichuo1.meguviz.android.runtime.resources.ResourceSnapshot;
import io.github.jichuo1.meguviz.android.runtime.resources.ResourceState;
import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;
import io.github.jichuo1.meguviz.drawable.meguviz.android.MeguvizBinding.UpdateResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The bridge against the real MeguvizAndroid runtime, with a hand-driven owner thread and frame source. */
public final class MeguvizBindingTest {
    /** Owner thread is the test thread; work posted from other threads runs when the test drains. */
    private static final class Dispatcher implements OwnerDispatcher {
        private final Thread owner = Thread.currentThread();
        private final ArrayDeque<Runnable> queue = new ArrayDeque<Runnable>();
        @Override public boolean isOwnerThread() { return Thread.currentThread() == owner; }
        @Override public synchronized boolean post(Runnable callback) { queue.add(callback); return true; }
        @Override public synchronized void remove(Runnable callback) { queue.remove(callback); }
        void drain() {
            while (true) {
                Runnable next;
                synchronized (this) { next = queue.poll(); }
                if (next == null) return;
                next.run();
            }
        }
    }

    private static final class Driver implements FrameDriver {
        private Callback pending;
        @Override public boolean request(Callback callback) { pending = callback; return true; }
        @Override public void remove(Callback callback) { if (pending == callback) pending = null; }
        void frame() { Callback callback = pending; pending = null; if (callback != null) callback.onFrame(16_000_000L); }
    }

    private static final class Res {
        final String name;
        final List<String> log;
        int released;
        Res(String name, List<String> log) { this.name = name; this.log = log; }
    }

    private static final SlotBinding.Releaser<Res> RELEASE = new SlotBinding.Releaser<Res>() {
        @Override public synchronized void release(Res value) { value.released++; value.log.add("release:" + value.name); }
    };

    private static ResourceSnapshot snapshot(int dpi) {
        return new ResourceSnapshot(dpi, 1f, "en", 0, 0, 360, 640, 0, "base");
    }

    private Dispatcher dispatcher;
    private Driver driver;
    private FrameScheduler scheduler;
    private LifecycleScope lifecycle;
    private ResourceState resources;
    private BoundedMailbox mailbox;
    private final AtomicLong registryRevision = new AtomicLong(1);
    private final AtomicReference<Throwable> sinkError = new AtomicReference<Throwable>();
    private final List<String> log = new ArrayList<String>();
    private MeguvizBinding binding;

    @Before public void setUp() {
        dispatcher = new Dispatcher();
        driver = new Driver();
        scheduler = new FrameScheduler(dispatcher, driver, error -> sinkError.set(error), 8);
        lifecycle = new LifecycleScope(dispatcher, error -> sinkError.set(error));
        resources = new ResourceState(dispatcher, "test", snapshot(320), 4);
        mailbox = new BoundedMailbox(lifecycle, scheduler, error -> sinkError.set(error), 4, 4, 4);
        binding = MeguvizBinding.create(lifecycle, resources, mailbox, () -> registryRevision.get(), 7);
    }

    @After public void tearDown() {
        lifecycle.close();
        resources.close();
        scheduler.close();
        assertNull("no failure reached the error sink", sinkError.get());
    }

    private void activate() {
        lifecycle.setAttached(true);
        lifecycle.setStarted(true);
        assertTrue(binding.sync());
    }

    private Res res(String name) { return new Res(name, log); }

    private static final BindingScope.Installer<Res> ACCEPT = new BindingScope.Installer<Res>() {
        @Override public boolean install(Res result) { return true; }
    };

    @Test public void inactiveLifecycleSuspendsTheScopeUntilItBecomesActive() {
        assertEquals(BindingScope.State.SUSPENDED, binding.scope().state());
        assertFalse(binding.isActive());
        try {
            binding.begin("background");
            fail("requests need an active lifecycle");
        } catch (IllegalStateException expected) {
            // the drawable scope refuses work while suspended
        }
        activate();
        assertEquals(BindingScope.State.BOUND, binding.scope().state());
        assertTrue(binding.isActive());
        assertEquals(7, binding.scope().ownerEpoch());
    }

    @Test public void projectionFollowsResourcesThemeAndRegistry() {
        BindingEnvironment first = binding.project();
        assertEquals(1, first.registryRevision());
        resources.invalidateTheme();
        BindingEnvironment themed = binding.project();
        assertTrue(themed.resourceRevision() > first.resourceRevision());
        resources.update(snapshot(480));
        BindingEnvironment resized = binding.project();
        assertTrue(resized.resourceRevision() > themed.resourceRevision());
        registryRevision.set(5);
        assertEquals(5, binding.project().registryRevision());
        assertEquals(3f, binding.density(), 0f);
        resources.update(snapshot(320));
        assertEquals(2f, binding.density(), 0f);
    }

    @Test public void unchangedProjectionReusesTheImmutableEnvironment() {
        BindingEnvironment first = binding.project();
        assertSame("an unchanged projection returns the same immutable instance", first, binding.project());
        resources.invalidateTheme();
        BindingEnvironment themed = binding.project();
        assertTrue("a theme change produces a new environment", themed != first);
        assertTrue(themed.resourceRevision() > first.resourceRevision());
        assertSame("the new projection is reused until something changes", themed, binding.project());
        registryRevision.incrementAndGet();
        BindingEnvironment registry = binding.project();
        assertTrue("a registry change produces a new environment", registry != themed);
        assertEquals(registryRevision.get(), registry.registryRevision());
        assertSame(registry, binding.project());
    }

    @Test public void commitInstallsThroughBothGates() {
        activate();
        MeguvizBinding.Request request = binding.begin("background");
        Res result = res("a");
        assertEquals(UpdateResult.COMMITTED, binding.commit(request, result, ACCEPT, RELEASE));
        assertEquals(0, result.released);
        try {
            binding.commit(request, res("again"), ACCEPT, RELEASE);
            fail("a request is single use");
        } catch (IllegalStateException expected) {
            // consumed
        }
    }

    @Test public void stoppedLifecycleIsInactiveAndDetachedWorkIsStale() {
        activate();
        MeguvizBinding.Request early = binding.begin("background");
        lifecycle.setStarted(false);
        Res whileStopped = res("stopped");
        // Stopping changes no epoch: the token is still current, the lifecycle just is not active.
        assertEquals(UpdateResult.INACTIVE, binding.commit(early, whileStopped, ACCEPT, RELEASE));
        assertEquals(1, whileStopped.released);
        assertEquals(BindingScope.State.SUSPENDED, binding.scope().state());

        lifecycle.setStarted(true);
        MeguvizBinding.Request fresh = binding.begin("background");
        assertEquals(UpdateResult.COMMITTED, binding.commit(fresh, res("fresh"), ACCEPT, RELEASE));

        MeguvizBinding.Request beforeDetach = binding.begin("background");
        lifecycle.setAttached(false);
        Res detached = res("detached");
        // Detaching bumps the attach epoch, which the lease token notices before activity is checked.
        assertEquals(UpdateResult.STALE, binding.commit(beforeDetach, detached, ACCEPT, RELEASE));
        assertEquals(1, detached.released);
        assertEquals(BindingScope.State.SUSPENDED, binding.scope().state());

        lifecycle.setAttached(true);
        MeguvizBinding.Request afterReattach = binding.begin("background");
        assertEquals(UpdateResult.COMMITTED, binding.commit(afterReattach, res("reattached"), ACCEPT, RELEASE));

        MeguvizBinding.Request beforeFlap = binding.begin("background");
        lifecycle.setAttached(false);
        lifecycle.setAttached(true);
        Res flapped = res("flapped");
        // Never observed inactive: only the lease token can tell that an attach epoch passed.
        assertEquals(UpdateResult.STALE, binding.commit(beforeFlap, flapped, ACCEPT, RELEASE));
        assertEquals(1, flapped.released);
    }

    @Test public void rebindAndResourceChangesInvalidateOutstandingRequests() {
        activate();
        MeguvizBinding.Request rebound = binding.begin("a");
        lifecycle.rebind();
        Res first = res("rebound");
        assertEquals(UpdateResult.STALE, binding.commit(rebound, first, ACCEPT, RELEASE));
        assertEquals(1, first.released);

        MeguvizBinding.Request themed = binding.begin("a");
        resources.invalidateTheme();
        Res second = res("themed");
        assertEquals(UpdateResult.STALE, binding.commit(themed, second, ACCEPT, RELEASE));
        assertEquals(1, second.released);

        MeguvizBinding.Request registry = binding.begin("a");
        registryRevision.incrementAndGet();
        Res third = res("registry");
        assertEquals(UpdateResult.STALE, binding.commit(registry, third, ACCEPT, RELEASE));
        assertEquals(1, third.released);

        MeguvizBinding.Request current = binding.begin("a");
        assertEquals(UpdateResult.COMMITTED, binding.commit(current, res("current"), ACCEPT, RELEASE));
    }

    @Test public void newerRequestForTheSameKeySupersedesAndOtherKeysAreIndependent() {
        activate();
        MeguvizBinding.Request older = binding.begin("a");
        MeguvizBinding.Request newer = binding.begin("a");
        MeguvizBinding.Request other = binding.begin("b");
        Res olderResult = res("older");
        assertEquals(UpdateResult.STALE, binding.commit(older, olderResult, ACCEPT, RELEASE));
        assertEquals(1, olderResult.released);
        assertEquals(UpdateResult.COMMITTED, binding.commit(newer, res("newer"), ACCEPT, RELEASE));
        assertEquals(UpdateResult.COMMITTED, binding.commit(other, res("other"), ACCEPT, RELEASE));
    }

    @Test public void decliningAndFailingInstallersReleaseWithoutClosingTheLifecycle() {
        activate();
        Res declined = res("declined");
        assertEquals(UpdateResult.REJECTED, binding.commit(binding.begin("a"), declined,
                new BindingScope.Installer<Res>() { @Override public boolean install(Res r) { return false; } }, RELEASE));
        assertEquals(1, declined.released);

        Res failing = res("failing");
        try {
            binding.commit(binding.begin("a"), failing, new BindingScope.Installer<Res>() {
                @Override public boolean install(Res r) { throw new IllegalArgumentException("installer failed"); }
            }, RELEASE);
            fail("installer failure propagates");
        } catch (IllegalArgumentException expected) {
            assertEquals("installer failed", expected.getMessage());
        }
        assertEquals(1, failing.released);
        assertFalse("the lifecycle survives an installer failure", lifecycle.isClosed());
        assertTrue(binding.isActive());
        assertEquals(UpdateResult.COMMITTED, binding.commit(binding.begin("a"), res("after"), ACCEPT, RELEASE));
    }

    @Test public void aFailingSyncReleasesTheResultBeforePropagating() {
        activate();
        MeguvizBinding.Request request = binding.begin("a");
        registryRevision.set(-1);
        Res result = res("unsyncable");
        try {
            binding.commit(request, result, ACCEPT, RELEASE);
            fail("an invalid registry revision cannot be projected");
        } catch (IllegalArgumentException expected) {
            // negative revision
        }
        assertEquals(1, result.released);
        registryRevision.set(1);
        assertEquals(UpdateResult.COMMITTED, binding.commit(binding.begin("a"), res("recovered"), ACCEPT, RELEASE));
    }

    @Test public void requestsBelongToOneBinding() {
        activate();
        LifecycleScope otherLifecycle = new LifecycleScope(dispatcher, error -> sinkError.set(error));
        ResourceState otherResources = new ResourceState(dispatcher, "other", snapshot(320), 2);
        MeguvizBinding other = MeguvizBinding.create(otherLifecycle, otherResources, null, () -> 1L, 1);
        otherLifecycle.setAttached(true);
        otherLifecycle.setStarted(true);
        MeguvizBinding.Request foreign = other.begin("a");
        try {
            binding.commit(foreign, res("foreign"), ACCEPT, RELEASE);
            fail("foreign request");
        } catch (IllegalArgumentException expected) {
            // rejected before any state changed
        }
        assertEquals(UpdateResult.COMMITTED, other.commit(foreign, res("own"), ACCEPT, RELEASE));
        otherLifecycle.close();
        otherResources.close();
    }

    @Test public void closingTheLifecycleClosesTheScopeAndClearsOwnedSlots() {
        activate();
        final Object[] holder = new Object[1];
        SlotBinding.Slot<Object> slot = new SlotBinding.Slot<Object>() {
            @Override public Object get() { return holder[0]; }
            @Override public void set(Object value) { holder[0] = value; }
        };
        SlotBinding<Object> owned = binding.scope().slot("background", slot, null);
        Object installed = new Object();
        assertTrue(owned.install(null, installed));
        MeguvizBinding.Request pending = binding.begin("background");
        lifecycle.close();
        assertEquals(BindingScope.State.CLOSED, binding.scope().state());
        assertNull("the slot was cleared with the lifecycle", holder[0]);
        try {
            binding.begin("background");
            fail("closed");
        } catch (IllegalStateException expected) {
            // closed
        }
        Res late = res("late");
        assertEquals(UpdateResult.CLOSED, binding.commit(pending, late, ACCEPT, RELEASE));
        assertEquals(1, late.released);
        binding.close();
        assertFalse(binding.sync());
    }

    @Test public void closingTheBindingDetachesFromTheLifecycle() {
        activate();
        binding.close();
        binding.close();
        assertEquals(BindingScope.State.CLOSED, binding.scope().state());
        assertFalse("closing the binding leaves the lifecycle open", lifecycle.isClosed());
        assertEquals(0, lifecycle.registrationCount() - 1 /* the mailbox's own */);
    }

    @Test public void postedUpdatesInstallInAFrameAndNewerOnesReplaceOlder() throws Exception {
        activate();
        final MeguvizBinding.Request first = binding.begin("a");
        final MeguvizBinding.Request second = binding.begin("a");
        final Res firstResult = res("first");
        final Res secondResult = res("second");
        final List<UpdateResult> results = new ArrayList<UpdateResult>();
        MeguvizBinding.Listener listener = new MeguvizBinding.Listener() {
            @Override public void onResult(UpdateResult result) { results.add(result); }
            @Override public void onFailure(Throwable failure) { throw new AssertionError(failure); }
        };
        final List<MeguvizBinding.Posting> postings = new ArrayList<MeguvizBinding.Posting>();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                postings.add(binding.post(first, firstResult, ACCEPT, RELEASE, listener));
                postings.add(binding.post(second, secondResult, ACCEPT, RELEASE, listener));
            }
        });
        worker.start();
        worker.join();
        assertTrue(postings.get(0).accepted() && postings.get(1).accepted());
        assertEquals("the older posting was released on the posting thread", 1, firstResult.released);
        assertEquals(0, secondResult.released);
        dispatcher.drain();
        driver.frame();
        assertEquals(1, results.size());
        assertEquals(UpdateResult.COMMITTED, results.get(0));
        assertEquals(0, secondResult.released);
        assertEquals(BoundedMailbox.Outcome.COMPLETED, postings.get(1).handle().outcome());
    }

    @Test public void postedUpdateInvalidatedBeforeTheFrameIsReleasedNotInstalled() throws Exception {
        activate();
        final MeguvizBinding.Request request = binding.begin("a");
        final Res result = res("late");
        final List<UpdateResult> results = new ArrayList<UpdateResult>();
        Thread worker = new Thread(new Runnable() {
            @Override public void run() {
                binding.post(request, result, ACCEPT, RELEASE, new MeguvizBinding.Listener() {
                    @Override public void onResult(UpdateResult r) { results.add(r); }
                    @Override public void onFailure(Throwable failure) { throw new AssertionError(failure); }
                });
            }
        });
        worker.start();
        worker.join();
        lifecycle.rebind();
        dispatcher.drain();
        driver.frame();
        assertTrue("the update never ran", results.isEmpty());
        assertEquals(1, result.released);
    }

    @Test public void postFailureGoesToTheListenerAndKeepsTheMailboxAlive() throws Exception {
        activate();
        final MeguvizBinding.Request request = binding.begin("a");
        final Res result = res("failing");
        final List<Throwable> failures = new ArrayList<Throwable>();
        binding.post(request, result, new BindingScope.Installer<Res>() {
            @Override public boolean install(Res r) { throw new IllegalStateException("boom"); }
        }, RELEASE, new MeguvizBinding.Listener() {
            @Override public void onResult(UpdateResult r) { throw new AssertionError("no result expected"); }
            @Override public void onFailure(Throwable failure) { failures.add(failure); }
        });
        dispatcher.drain();
        driver.frame();
        assertEquals(1, failures.size());
        assertEquals(1, result.released);
        assertFalse(mailbox.isClosed());
        MeguvizBinding.Request next = binding.begin("a");
        Res ok = res("ok");
        binding.post(next, ok, ACCEPT, RELEASE, null);
        dispatcher.drain();
        driver.frame();
        assertEquals(0, ok.released);
    }

    @Test public void postWithoutAMailboxOrAfterCloseIsRefused() throws Exception {
        activate();
        LifecycleScope bare = new LifecycleScope(dispatcher, error -> sinkError.set(error));
        ResourceState bareResources = new ResourceState(dispatcher, "bare", snapshot(320), 2);
        MeguvizBinding noMailbox = MeguvizBinding.create(bare, bareResources, null, () -> 1L, 1);
        bare.setAttached(true);
        bare.setStarted(true);
        MeguvizBinding.Request request = noMailbox.begin("a");
        try {
            noMailbox.post(request, res("x"), ACCEPT, RELEASE, null);
            fail("no mailbox");
        } catch (IllegalStateException expected) {
            // needs a mailbox
        }
        bare.close();
        bareResources.close();

        MeguvizBinding.Request orphan = binding.begin("a");
        Res refused = res("refused");
        mailbox.close();
        MeguvizBinding.Posting posting = binding.post(orphan, refused, ACCEPT, RELEASE, null);
        assertFalse(posting.accepted());
        assertEquals(BoundedMailbox.Admission.REJECTED_CLOSED, posting.admission());
        assertEquals("a refused posting is released by the bridge", 1, refused.released);
        assertNotNull(posting.admission());
        assertSame(null, posting.handle());
    }

    @Test public void shortCreateIsTheFullFormWithNoMailboxAConstantRegistryAndEpochZero() {
        LifecycleScope shortLifecycle = new LifecycleScope(dispatcher, error -> sinkError.set(error));
        ResourceState shortResources = new ResourceState(dispatcher, "short", snapshot(320), 2);
        LifecycleScope fullLifecycle = new LifecycleScope(dispatcher, error -> sinkError.set(error));
        ResourceState fullResources = new ResourceState(dispatcher, "full", snapshot(320), 2);
        MeguvizBinding shortForm = MeguvizBinding.create(shortLifecycle, shortResources);
        MeguvizBinding fullForm = MeguvizBinding.create(fullLifecycle, fullResources, null, () -> 0L, 0);
        MeguvizBinding[] both = {shortForm, fullForm};
        LifecycleScope[] lifecycles = {shortLifecycle, fullLifecycle};
        ResourceState[] states = {shortResources, fullResources};
        for (int i = 0; i < both.length; i++) {
            MeguvizBinding each = both[i];
            assertEquals(BindingScope.State.SUSPENDED, each.scope().state());
            lifecycles[i].setAttached(true);
            lifecycles[i].setStarted(true);
            assertTrue(each.isActive());
            assertEquals(0, each.scope().ownerEpoch());
            assertEquals(0, each.project().registryRevision());
            assertEquals(2f, each.density(), 0f);
            assertSame("an unchanged projection is still reused", each.project(), each.project());

            MeguvizBinding.Request request = each.begin("background");
            assertEquals(UpdateResult.COMMITTED, each.commit(request, res("first" + i), ACCEPT, RELEASE));
            // Resources still invalidate: the lifecycle and resource authorities are the real ones.
            MeguvizBinding.Request beforeTheme = each.begin("background");
            states[i].invalidateTheme();
            Res stale = res("stale" + i);
            assertEquals(UpdateResult.STALE, each.commit(beforeTheme, stale, ACCEPT, RELEASE));
            assertEquals(1, stale.released);
            try {
                each.post(each.begin("background"), res("posted" + i), ACCEPT, RELEASE, null);
                fail("no mailbox");
            } catch (IllegalStateException expected) {
                assertEquals("created without a mailbox", expected.getMessage());
            }
        }
        assertEquals(shortForm.project().resourceRevision(), fullForm.project().resourceRevision());
        // Closing the lifecycle closes the bridge, as with the full form.
        shortLifecycle.close();
        fullLifecycle.close();
        assertEquals(BindingScope.State.CLOSED, shortForm.scope().state());
        assertEquals(fullForm.scope().state(), shortForm.scope().state());
        shortResources.close();
        fullResources.close();
        try {
            MeguvizBinding.create(null, shortResources);
            fail("lifecycle is required");
        } catch (NullPointerException expected) {
            assertEquals("lifecycle", expected.getMessage());
        }
    }

    @Test public void densityFallsBackToOneWhenDpiIsNotPositive() {
        resources.update(snapshot(0));
        assertEquals(1f, binding.density(), 0f);
        resources.update(snapshot(-160));
        assertEquals(1f, binding.density(), 0f);
        resources.update(snapshot(320));
        assertEquals(2f, binding.density(), 0f);
    }

    @Test public void beginWithClosedMailboxDoesNotAdvanceDrawableScope() {
        activate();
        MeguvizBinding.Request earlier = binding.begin("a");
        mailbox.close();
        try {
            binding.begin("new-key");
            fail("closed mailbox cannot allocate a new slot");
        } catch (IllegalStateException expected) {
            // rejected before advancing scope
        }
        Res stillValid = res("still-valid");
        assertEquals(UpdateResult.COMMITTED, binding.commit(earlier, stillValid, ACCEPT, RELEASE));
        assertEquals(0, stillValid.released);
    }

    @Test public void listenerOnResultFailureAfterCommitDoesNotTriggerOnFailure() {
        activate();
        MeguvizBinding.Request request = binding.begin("a");
        Res committed = res("committed");
        final int[] failures = {0};
        binding.post(request, committed, ACCEPT, RELEASE, new MeguvizBinding.Listener() {
            @Override public void onResult(UpdateResult result) {
                assertEquals(UpdateResult.COMMITTED, result);
                throw new IllegalStateException("listener-boom");
            }
            @Override public void onFailure(Throwable failure) { failures[0]++; }
        });
        dispatcher.drain();
        driver.frame();
        assertEquals("onResult throw must not trigger onFailure for a committed result", 0, failures[0]);
        assertEquals("committed result must not be released", 0, committed.released);
        assertTrue("listener throw propagates to mailbox error sink", sinkError.get() instanceof IllegalStateException);
        sinkError.set(null);
    }

    @Test public void rejectedPostingsReuseSingletonInstances() {
        activate();
        MeguvizBinding.Request first = binding.begin("a");
        MeguvizBinding.Request second = binding.begin("b");
        mailbox.close();
        Res r1 = res("r1");
        Res r2 = res("r2");
        MeguvizBinding.Posting p1 = binding.post(first, r1, ACCEPT, RELEASE, null);
        MeguvizBinding.Posting p2 = binding.post(second, r2, ACCEPT, RELEASE, null);
        assertFalse(p1.accepted());
        assertSame("rejected postings share immutable singletons", p1, p2);
        assertEquals(1, r1.released);
        assertEquals(1, r2.released);
    }

    @Test public void fatalErrorDuringPostedInstallIsNotSwallowedByListener() {
        activate();
        MeguvizBinding.Request request = binding.begin("a");
        Res victim = res("fatal");
        final int[] listenerCalls = {0};
        binding.post(request, victim, new BindingScope.Installer<Res>() {
            @Override public boolean install(Res r) { throw new LinkageError("fatal-linkage"); }
        }, RELEASE, new MeguvizBinding.Listener() {
            @Override public void onResult(UpdateResult r) { listenerCalls[0]++; }
            @Override public void onFailure(Throwable failure) { listenerCalls[0]++; }
        });
        dispatcher.drain();
        boolean propagated = false;
        try {
            driver.frame();
        } catch (LinkageError expected) {
            propagated = "fatal-linkage".equals(expected.getMessage());
        }
        assertTrue("fatal LinkageError must propagate instead of being swallowed", propagated);
        assertEquals("listener must not swallow fatal Error", 0, listenerCalls[0]);
        assertEquals("result is still released before fatal Error propagates", 1, victim.released);
        sinkError.set(null);
    }

    @Test public void sharedLeaseIsReusedWithinSameEpochAcrossKeysAndRepeatedBegins() {
        activate();
        MeguvizBinding.Request firstA = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease = binding.sharedLeaseForTest();
        assertNotNull(lease);
        MeguvizBinding.Request secondA = binding.begin("a");
        MeguvizBinding.Request firstB = binding.begin("b");
        assertSame("repeated begin in same epoch reuses the shared BindingLease", lease, binding.sharedLeaseForTest());
        assertSame("same-epoch requests share the same WorkToken", MeguvizBinding.tokenOf(firstA), MeguvizBinding.tokenOf(secondA));
        assertSame("different keys in same epoch share the same WorkToken", MeguvizBinding.tokenOf(firstA), MeguvizBinding.tokenOf(firstB));
        assertFalse(lease.isClosed());

        // Per-key staleness and independent keys still work identically with the shared token.
        Res staleA = res("stale-a");
        Res freshA = res("fresh-a");
        Res freshB = res("fresh-b");
        assertEquals(UpdateResult.STALE, binding.commit(firstA, staleA, ACCEPT, RELEASE));
        assertEquals(1, staleA.released);
        assertEquals(UpdateResult.COMMITTED, binding.commit(secondA, freshA, ACCEPT, RELEASE));
        assertEquals(UpdateResult.COMMITTED, binding.commit(firstB, freshB, ACCEPT, RELEASE));
        assertEquals(0, freshA.released);
        assertEquals(0, freshB.released);
        assertFalse("committing requests must not close the shared lease", lease.isClosed());
    }

    @Test public void sharedLeaseRotatesAndClosesOldLeaseOnEpochInvalidation() {
        activate();
        MeguvizBinding.Request beforeRebind = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease1 = binding.sharedLeaseForTest();
        lifecycle.rebind();
        MeguvizBinding.Request afterRebind = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease2 = binding.sharedLeaseForTest();
        assertTrue("old shared lease is closed when rotated", lease1.isClosed());
        assertFalse("new shared lease stays open", lease2.isClosed());
        assertTrue("new epoch gets a distinct WorkToken", MeguvizBinding.tokenOf(beforeRebind) != MeguvizBinding.tokenOf(afterRebind));

        Res stale = res("before-rebind");
        assertEquals(UpdateResult.STALE, binding.commit(beforeRebind, stale, ACCEPT, RELEASE));
        assertEquals(1, stale.released);

        // Theme invalidation also rotates and closes the previous shared lease.
        resources.invalidateTheme();
        MeguvizBinding.Request afterTheme = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease3 = binding.sharedLeaseForTest();
        assertTrue(lease2.isClosed());
        assertFalse(lease3.isClosed());
        Res staleTheme = res("after-rebind-before-theme");
        assertEquals(UpdateResult.STALE, binding.commit(afterRebind, staleTheme, ACCEPT, RELEASE));
        assertEquals(1, staleTheme.released);
        Res freshTheme = res("after-theme");
        assertEquals(UpdateResult.COMMITTED, binding.commit(afterTheme, freshTheme, ACCEPT, RELEASE));
        assertEquals(0, freshTheme.released);

        // Detach + reattach invalidates attach epoch and rotates the shared lease.
        lifecycle.setAttached(false);
        lifecycle.setAttached(true);
        MeguvizBinding.Request afterReattach = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease4 = binding.sharedLeaseForTest();
        assertTrue(lease3.isClosed());
        assertFalse(lease4.isClosed());
        Res freshAttach = res("after-reattach");
        assertEquals(UpdateResult.COMMITTED, binding.commit(afterReattach, freshAttach, ACCEPT, RELEASE));
        assertEquals(0, freshAttach.released);
    }

    @Test public void closingBindingClosesSharedLeaseAndInvalidatesPendingMailboxPosts() {
        activate();
        MeguvizBinding.Request queued = binding.begin("a");
        io.github.jichuo1.meguviz.android.runtime.core.BindingLease lease = binding.sharedLeaseForTest();
        Res pending = res("pending");
        MeguvizBinding.Posting posting = binding.post(queued, pending, ACCEPT, RELEASE, null);
        assertTrue(posting.accepted());

        binding.close();
        assertTrue("closing MeguvizBinding closes its sharedLease", lease.isClosed());
        assertNull("sharedLease reference is cleared on close", binding.sharedLeaseForTest());

        // Lifecycle remains open, yet the queued post sees the closed lease token and releases.
        dispatcher.drain();
        driver.frame();
        assertEquals("pending post is released after binding close", 1, pending.released);
    }

    @Test public void concurrentPostDrainSupersedeAndClosePoolRemainsExactAndDropsSlots() throws Exception {
        activate();
        final java.util.concurrent.atomic.AtomicInteger committed = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger released = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger totalPosted = new java.util.concurrent.atomic.AtomicInteger();
        final BindingScope.Installer<Res> countingAccept = new BindingScope.Installer<Res>() {
            @Override public boolean install(Res result) {
                committed.incrementAndGet();
                return true;
            }
        };
        final SlotBinding.Releaser<Res> countingRelease = new SlotBinding.Releaser<Res>() {
            @Override public void release(Res value) {
                synchronized (value) {
                    value.released++;
                }
                released.incrementAndGet();
            }
        };
        final String[] keys = { "a", "b", "c" };
        final int rounds = 60;
        final int perRound = 4;
        final List<Res> all = Collections.synchronizedList(new ArrayList<Res>());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            for (int r = 0; r < rounds; r++) {
                final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
                final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(perRound);
                final MeguvizBinding.Request[] reqs = new MeguvizBinding.Request[perRound];
                for (int i = 0; i < perRound; i++) {
                    reqs[i] = binding.begin(keys[(r + i) % keys.length]);
                }
                for (int i = 0; i < perRound; i++) {
                    final MeguvizBinding.Request req = reqs[i];
                    final Res item = new Res("r" + r + "-" + i, log);
                    all.add(item);
                    totalPosted.incrementAndGet();
                    pool.execute(new Runnable() {
                        @Override public void run() {
                            try {
                                go.await();
                                binding.post(req, item, countingAccept, countingRelease, null);
                            } catch (InterruptedException ignored) {
                            } finally {
                                done.countDown();
                            }
                        }
                    });
                }
                go.countDown();
                assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS));
                // Interleave drains every second round to exercise both superseding and execution.
                if ((r & 1) == 1) {
                    dispatcher.drain();
                    driver.frame();
                }
            }
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
        }
        dispatcher.drain();
        driver.frame();
        assertEquals("every posted result is either committed or released exactly once",
                totalPosted.get(), committed.get() + released.get());
        for (int i = 0; i < all.size(); i++) {
            assertTrue("no double-release for item " + i, all.get(i).released <= 1);
        }

        // Closing drops both pooled work slots so closed bindings retain no work nodes.
        binding.close();
        java.lang.reflect.Field slot0 = MeguvizBinding.class.getDeclaredField("workSlot0");
        java.lang.reflect.Field slot1 = MeguvizBinding.class.getDeclaredField("workSlot1");
        slot0.setAccessible(true);
        slot1.setAccessible(true);
        assertNull("workSlot0 cleared on close", slot0.get(binding));
        assertNull("workSlot1 cleared on close", slot1.get(binding));
    }

    @Test public void throwingReleaserDoesNotCorruptPooledWorkOnRejectedPost() {
        activate();
        // Saturate state capacity=4 with 4 distinct keys, then cause REJECTED_CAPACITY on key 5.
        for (int i = 0; i < 4; i++) {
            MeguvizBinding.Request req = binding.begin("k" + i);
            assertTrue(binding.post(req, res("v" + i), ACCEPT, RELEASE, null).accepted());
        }
        MeguvizBinding.Request rejectedReq = binding.begin("k4");
        try {
            binding.post(rejectedReq, res("boom"), ACCEPT, new SlotBinding.Releaser<Res>() {
                @Override public void release(Res value) { throw new IllegalStateException("releaser-boom"); }
            }, null);
            fail("throwing releaser on rejected post must propagate");
        } catch (IllegalStateException expected) {
            assertEquals("releaser-boom", expected.getMessage());
        }
        // Drain pending slots and verify subsequent posts still commit cleanly.
        dispatcher.drain();
        driver.frame();
        MeguvizBinding.Request after = binding.begin("k0");
        Res ok = res("ok");
        assertTrue(binding.post(after, ok, ACCEPT, RELEASE, null).accepted());
        dispatcher.drain();
        driver.frame();
        assertEquals(0, ok.released);
    }

    @Test public void combineFailureGuardsSelfSuppressionAndPromotesFatalOverNonFatalError() {
        RuntimeException same = new IllegalStateException("same");
        assertSame(same, MeguvizBinding.combineFailure(same, same));

        AssertionError nonFatal = new AssertionError("assertion");
        LinkageError fatal = new LinkageError("fatal");
        Throwable combined = MeguvizBinding.combineFailure(nonFatal, fatal);
        assertSame("fatal Error must be promoted over non-fatal Error", fatal, combined);
        assertEquals(1, combined.getSuppressed().length);
        assertSame(nonFatal, combined.getSuppressed()[0]);
    }

    @Test public void threeArgFactoryCommitsPostedWorkAndRejectsClosedOrForeignThreadMailbox() throws Exception {
        activate();
        MeguvizBinding shortBinding = MeguvizBinding.create(lifecycle, resources, mailbox);
        assertEquals(0L, shortBinding.scope().ownerEpoch());
        assertEquals(0L, shortBinding.project().registryRevision());
        assertTrue(shortBinding.isActive());

        MeguvizBinding.Request req = shortBinding.begin("bg");
        Res item = res("three-arg");
        final AtomicReference<UpdateResult> outcome = new AtomicReference<UpdateResult>();
        MeguvizBinding.Posting posting = shortBinding.post(req, item, ACCEPT, RELEASE, new MeguvizBinding.Listener() {
            @Override public void onResult(UpdateResult result) { outcome.set(result); }
            @Override public void onFailure(Throwable failure) { fail("unexpected failure: " + failure); }
        });
        assertTrue(posting.accepted());
        dispatcher.drain();
        driver.frame();
        assertEquals(UpdateResult.COMMITTED, outcome.get());
        assertEquals(0, item.released);
        shortBinding.close();

        // 3-arg factory with null mailbox behaves like 2-arg create: post throws ISE, commit succeeds.
        MeguvizBinding noMailbox = MeguvizBinding.create(lifecycle, resources, null);
        MeguvizBinding.Request noMailReq = noMailbox.begin("bg");
        Res direct = res("no-mail");
        try {
            noMailbox.post(noMailReq, direct, ACCEPT, RELEASE, null);
            fail("post without mailbox must fail");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("mailbox"));
        }
        assertEquals(UpdateResult.COMMITTED, noMailbox.commit(noMailReq, direct, ACCEPT, RELEASE));
        assertEquals(0, direct.released);
        noMailbox.close();

        // Closed mailbox is rejected at construction.
        BoundedMailbox closedMailbox = new BoundedMailbox(lifecycle, scheduler, error -> sinkError.set(error), 2, 2, 2);
        closedMailbox.close();
        try {
            MeguvizBinding.create(lifecycle, resources, closedMailbox);
            fail("closed mailbox must be rejected at construction");
        } catch (IllegalStateException expected) {
            // expected
        }

        // Mailbox owned by a different thread is rejected at construction.
        final AtomicReference<BoundedMailbox> foreignMailbox = new AtomicReference<BoundedMailbox>();
        final AtomicReference<LifecycleScope> foreignLifecycle = new AtomicReference<LifecycleScope>();
        final AtomicReference<FrameScheduler> foreignScheduler = new AtomicReference<FrameScheduler>();
        Thread other = new Thread(new Runnable() {
            @Override public void run() {
                Dispatcher otherDispatcher = new Dispatcher();
                Driver otherDriver = new Driver();
                FrameScheduler otherSched = new FrameScheduler(otherDispatcher, otherDriver, error -> {}, 4);
                LifecycleScope otherLife = new LifecycleScope(otherDispatcher, error -> {});
                BoundedMailbox otherBox = new BoundedMailbox(otherLife, otherSched, error -> {}, 2, 2, 2);
                foreignScheduler.set(otherSched);
                foreignLifecycle.set(otherLife);
                foreignMailbox.set(otherBox);
            }
        });
        other.start();
        other.join();
        try {
            MeguvizBinding.create(lifecycle, resources, foreignMailbox.get());
            fail("mailbox owned by a different thread must be rejected at construction");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    @Test public void syncIsolatesRegistryIllegalStateExceptionWithoutClosingBinding() {
        final AtomicReference<RuntimeException> registryError = new AtomicReference<RuntimeException>();
        final AtomicLong customRev = new AtomicLong(1L);
        MeguvizBinding custom = MeguvizBinding.create(lifecycle, resources, mailbox, new MeguvizBinding.RegistrySource() {
            @Override public long revision() {
                RuntimeException failNow = registryError.get();
                if (failNow != null) throw failNow;
                return customRev.get();
            }
        }, 11L);
        lifecycle.setAttached(true);
        lifecycle.setStarted(true);
        assertTrue(custom.sync());

        // Host IllegalStateException from registry.revision() must propagate without closing the binding.
        IllegalStateException registryDown = new IllegalStateException("registry-temporarily-unavailable");
        registryError.set(registryDown);
        try {
            custom.sync();
            fail("registry IllegalStateException must propagate out of sync()");
        } catch (IllegalStateException caught) {
            assertSame(registryDown, caught);
        }
        registryError.set(null);
        assertEquals("binding must remain open after registry ISE", BindingScope.State.BOUND, custom.scope().state());
        assertTrue("binding still active after registry recovers", custom.isActive());

        // Negative registry revision throws IllegalArgumentException without closing binding.
        customRev.set(-1L);
        try {
            custom.sync();
            fail("negative registry revision must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("-1"));
        }
        customRev.set(2L);
        assertTrue(custom.sync());
        assertEquals(2L, custom.project().registryRevision());

        // Closing ResourceState (not registry) still closes the binding cleanly via sync().
        resources.close();
        assertTrue(custom.sync());
        assertEquals(BindingScope.State.CLOSED, custom.scope().state());
    }

    @Test public void beginFailureRollsBackNewlyAllocatedMailboxSlot() {
        activate();
        // Saturate BindingScope's 64-key request cap directly so scope.begin("overflow") throws ISE.
        for (int i = 0; i < 64; i++) {
            binding.scope().begin("direct-" + i);
        }
        assertEquals(0, binding.slotCountForTest());
        try {
            binding.begin("overflow");
            fail("scope.begin beyond 64 keys must fail");
        } catch (IllegalStateException expected) {
            // expected
        }
        assertEquals("failed begin() must not leak a newly allocated mailbox slot", 0, binding.slotCountForTest());
    }
}
