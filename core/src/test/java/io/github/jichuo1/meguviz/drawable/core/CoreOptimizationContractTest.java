// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.core;

import io.github.jichuo1.meguviz.drawable.binding.BindingEnvironment;
import io.github.jichuo1.meguviz.drawable.binding.BindingScope;
import io.github.jichuo1.meguviz.drawable.binding.SlotBinding;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache.EvictionReason;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache.Status;
import io.github.jichuo1.meguviz.drawable.cache.FlightCache.Ticket;
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe;
import io.github.jichuo1.meguviz.drawable.model.FillSpec;
import io.github.jichuo1.meguviz.drawable.model.LayoutMetrics;
import io.github.jichuo1.meguviz.drawable.model.Length;
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import io.github.jichuo1.meguviz.drawable.model.StateSpec;
import io.github.jichuo1.meguviz.drawable.model.StrokeSpec;
import io.github.jichuo1.meguviz.drawable.spi.ShapeProviderConformance;
import io.github.jichuo1.meguviz.drawable.spi.ShapeProviderDescriptor;
import io.github.jichuo1.meguviz.drawable.spi.ShapeProviderFactory;
import io.github.jichuo1.meguviz.drawable.spi.ShapeProviderRegistry;
import io.github.jichuo1.meguviz.drawable.spi.ShapeRequest;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Standalone regression and contract suite covering Wave 2 P0/P1 fixes, memory-pressure cache
 * trimming ({@link FlightCache#clear} / {@link FlightCache#trimToWeight}), lock-free strict LRU,
 * compiled state matcher modes (K=0..65), zero-allocation geometry/model APIs, binding reentrancy,
 * and SPI edge cases.
 */
public final class CoreOptimizationContractTest {
    private static int checks;

    private CoreOptimizationContractTest() {}

    public static void main(String[] args) throws Exception {
        int passed = run();
        System.out.println("CoreOptimizationContractTest: " + passed + " checks passed");
    }

    /** Executes the full suite and returns the number of individual assertions checked. */
    public static int run() throws Exception {
        checks = 0;
        flightCacheWeightOverflow();
        flightCacheAbandonRunningRespectsMaxFlights();
        flightCacheStrictLruAndConcurrentReads();
        flightCacheClearAndTrimToWeight();
        flightCacheBuilderAndStatsEdgeCases();
        flightCacheMergedTicketChainAndCleanup();
        bindingScopeClaimLeakAndCloseReentrancy();
        bindingScopeEpochSnapshotAndErrorHardening();
        slotBindingSameInstanceEnsureAndReentrancy();
        cornerRadiiNegativeZeroUnderflowAndNormalizeInto();
        modelSpecsAndConvenienceFactories();
        stateMatcherAllModesAndBitBoundaries();
        spiNullIdAndThrowingFactory();
        stateMatcherCacheZeroAllocHitTrimAndClear();
        flightCacheFatalErrorsTerminalOwnerAndDrainShrink();
        bindingScopeSlotEarlyCloseReleasesKey();
        shapeSpecFourArgAndSpiEqualityAndDiagnostics();
        return checks;
    }

    private static final class ManualExecutor implements Executor {
        private final ArrayDeque<Runnable> queue = new ArrayDeque<Runnable>();
        @Override public synchronized void execute(Runnable task) { queue.add(task); }
        void runAll() {
            while (true) {
                Runnable next;
                synchronized (this) { next = queue.poll(); }
                if (next == null) return;
                next.run();
            }
        }
    }

    private static final class ManualPoster implements FlightCache.OwnerPoster {
        private final ArrayDeque<Runnable> queue = new ArrayDeque<Runnable>();
        @Override public synchronized boolean post(Runnable task) { queue.add(task); return true; }
        void drain() {
            while (true) {
                Runnable next;
                synchronized (this) { next = queue.poll(); }
                if (next == null) return;
                next.run();
            }
        }
    }

    private static final class QuietSubscriber implements FlightCache.Subscriber<String> {
        final List<String> events = Collections.synchronizedList(new ArrayList<String>());
        @Override public boolean isCurrent() { return true; }
        @Override public void onReady(String value) { events.add("ready:" + value); }
        @Override public void onFailed(Throwable failure) { events.add("failed:" + failure); }
    }

    private static void flightCacheWeightOverflow() throws Exception {
        ManualExecutor workers = new ManualExecutor();
        ManualPoster owner = new ManualPoster();
        final List<String> evicted = new ArrayList<String>();
        final long hugeWeight = 5_000_000_000_000_000_000L; // 5e18; two entries overflow signed long
        FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner)
                .maxWeight(Long.MAX_VALUE - 1L)
                .weigher(new FlightCache.Weigher<String>() {
                    @Override public long weigh(String value) { return hugeWeight; }
                })
                .evictionListener(new FlightCache.EvictionListener<String, String>() {
                    @Override public void onEvicted(String key, String value, EvictionReason reason) {
                        evicted.add(key + ":" + reason);
                    }
                }).build();
        cache.computeNow("a", (k, c) -> "va");
        cache.computeNow("b", (k, c) -> "vb");
        FlightCache.Stats stats = cache.stats();
        check(stats.entries == 1 && stats.weight == hugeWeight && stats.evictions == 1
                && cache.peek("a") == null && "vb".equals(cache.peek("b"))
                && evicted.equals(Arrays.asList("a:CAPACITY")),
                "huge weights near Long.MAX_VALUE evict without signed long overflow: " + stats);
        cache.close();

        // Weigher configured without explicit maxWeight (default Long.MAX_VALUE) must also never overflow.
        FlightCache<String, String> weigherOnly = FlightCache.<String, String>builder(workers, owner)
                .weigher(v -> hugeWeight).build();
        weigherOnly.computeNow("x", (k, c) -> "vx");
        weigherOnly.computeNow("y", (k, c) -> "vy");
        FlightCache.Stats s2 = weigherOnly.stats();
        check(s2.entries == 1 && s2.weight == hugeWeight && s2.evictions == 1
                && weigherOnly.peek("x") == null && "vy".equals(weigherOnly.peek("y")),
                "weigher-only cache without maxWeight evicts before signed long overflow: " + s2);
        weigherOnly.close();
    }

    private static void flightCacheAbandonRunningRespectsMaxFlights() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            ManualPoster owner = new ManualPoster();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(pool, owner)
                    .maxFlights(1).abandonRunning(true).build();
            final CountDownLatch started = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            Ticket<String> first = cache.request("k", new FlightCache.Producer<String, String>() {
                @Override public String produce(String key, FlightCache.Cancellation c) throws Exception {
                    started.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    return "v1";
                }
            }, new QuietSubscriber());
            check(started.await(5, TimeUnit.SECONDS) && first.status() == Status.STARTED,
                    "first flight started and running");
            check(first.cancel(), "cancelling running flight marks it abandoned");
            Ticket<String> second = cache.request("k", (k, c) -> "v2", new QuietSubscriber());
            check(second.status() == Status.REJECTED_CAPACITY && cache.stats().flights == 1,
                    "a cancelled running flight still counts against maxFlights=1: " + second.status());
            release.countDown();
            pool.shutdown();
            check(pool.awaitTermination(5, TimeUnit.SECONDS) && cache.stats().flights == 0,
                    "detached flight accounting drains back to 0");
            cache.close();
        } finally {
            pool.shutdownNow();
        }

        // maxFlights=2 allows one replacement while the first cancelled flight is still running, then rejects a third.
        ExecutorService pool2 = Executors.newFixedThreadPool(2);
        try {
            ManualPoster owner = new ManualPoster();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(pool2, owner)
                    .maxFlights(2).abandonRunning(true).build();
            final CountDownLatch s1 = new CountDownLatch(1), s2 = new CountDownLatch(1);
            final CountDownLatch r1 = new CountDownLatch(1), r2 = new CountDownLatch(1);
            Ticket<String> t1 = cache.request("k", (k, c) -> {
                s1.countDown();
                r1.await(5, TimeUnit.SECONDS);
                return "v1";
            }, new QuietSubscriber());
            check(s1.await(5, TimeUnit.SECONDS), "first running");
            t1.cancel();
            Ticket<String> t2 = cache.request("k", (k, c) -> {
                s2.countDown();
                r2.await(5, TimeUnit.SECONDS);
                return "v2";
            }, new QuietSubscriber());
            check(t2.status() == Status.STARTED && s2.await(5, TimeUnit.SECONDS) && cache.stats().flights == 2,
                    "detached first plus active second count as 2 flights: " + cache.stats());
            t2.cancel();
            Ticket<String> t3 = cache.request("k", (k, c) -> "v3", new QuietSubscriber());
            check(t3.status() == Status.REJECTED_CAPACITY, "third request rejected at maxFlights=2");
            r1.countDown();
            r2.countDown();
            pool2.shutdown();
            check(pool2.awaitTermination(5, TimeUnit.SECONDS) && cache.stats().flights == 0,
                    "both detached flights release their flight count");
            cache.close();
        } finally {
            pool2.shutdownNow();
        }
    }

    private static void flightCacheStrictLruAndConcurrentReads() throws Exception {
        ManualExecutor workers = new ManualExecutor();
        ManualPoster owner = new ManualPoster();
        final List<String> evicted = new ArrayList<String>();
        FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner)
                .maxEntries(3)
                .evictionListener((k, v, r) -> evicted.add(k + ":" + r))
                .build();
        cache.computeNow("a", (k, c) -> "va");
        cache.computeNow("b", (k, c) -> "vb");
        cache.computeNow("c", (k, c) -> "vc");
        // Promote 'a' via peek, then 'b' via request hit; 'c' is now least recently used.
        check("va".equals(cache.peek("a")), "peek hits a");
        Ticket<String> hitB = cache.request("b", (k, c) -> "unused", new QuietSubscriber());
        Ticket<String> hitB2 = cache.request("b", (k, c) -> "unused", new QuietSubscriber());
        check(hitB.status() == Status.READY && "vb".equals(hitB.value()) && hitB == hitB2,
                "request hit returns pre-built immutable readyTicket");
        // Touch 'a' again so order becomes [c, b, a].
        check("va".equals(cache.peek("a")), "peek promotes a past b");
        cache.computeNow("d", (k, c) -> "vd");
        check(cache.peek("c") == null && cache.peek("b") != null && cache.peek("a") != null
                && evicted.equals(Arrays.asList("c:CAPACITY")),
                "strict LRU evicts c first: " + evicted);
        cache.computeNow("e", (k, c) -> "ve");
        check(cache.peek("d") == null, "d was untouched since publish and becomes LRU after peeking b and a");
        cache.close();

        if (!Boolean.getBoolean("meguviz.test.stress")) {
            return;
        }
        // Concurrent multi-reader + writer + trim stress (opt-in via meguviz.test.stress).
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            final FlightCache<Integer, String> concurrent = FlightCache.<Integer, String>builder(pool, owner)
                    .maxEntries(16).maxWeight(64).weigher(v -> 4L).build();
            for (int i = 0; i < 8; i++) concurrent.computeNow(i, (k, c) -> "v" + k);
            final AtomicReference<Throwable> error = new AtomicReference<Throwable>();
            final CountDownLatch go = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(5);
            for (int t = 0; t < 4; t++) {
                final int seed = t;
                new Thread(() -> {
                    Random rng = new Random(seed);
                    try {
                        go.await();
                        for (int i = 0; i < 5000; i++) {
                            concurrent.peek(rng.nextInt(16));
                            if ((i & 31) == 0) {
                                concurrent.request(rng.nextInt(8), (k, c) -> "v" + k, new QuietSubscriber());
                            }
                        }
                    } catch (Throwable thrown) {
                        error.compareAndSet(null, thrown);
                    } finally {
                        done.countDown();
                    }
                }).start();
            }
            new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < 500; i++) {
                        concurrent.computeNow(i & 31, (k, c) -> "v" + k);
                        if ((i & 63) == 0) concurrent.trimToWeight(32);
                    }
                } catch (Throwable thrown) {
                    error.compareAndSet(null, thrown);
                } finally {
                    done.countDown();
                }
            }).start();
            go.countDown();
            check(done.await(15, TimeUnit.SECONDS) && error.get() == null,
                    "concurrent lock-free reads with writes and trims succeed: " + error.get());
            FlightCache.Stats s = concurrent.stats();
            check(s.entries <= 16 && s.weight <= 64 && s.hits > 0, "bounds held under concurrency: " + s);
            concurrent.close();
            pool.shutdown();
            check(pool.awaitTermination(5, TimeUnit.SECONDS), "pool stopped cleanly");
        } finally {
            pool.shutdownNow();
        }
    }

    private static void flightCacheClearAndTrimToWeight() throws Exception {
        ManualExecutor workers = new ManualExecutor();
        ManualPoster owner = new ManualPoster();
        final List<String> evicted = new ArrayList<String>();
        FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner)
                .maxWeight(100)
                .weigher(v -> v.startsWith("zero") ? 0L : 10L)
                .evictionListener((k, v, r) -> evicted.add(k + ":" + r))
                .build();
        cache.computeNow("a", (k, c) -> "va");
        cache.computeNow("b", (k, c) -> "vb");
        cache.computeNow("c", (k, c) -> "vc");
        // Promote 'a' so LRU order is [b, c, a].
        cache.peek("a");
        // Queue an in-flight request that must survive trimToWeight() and clear().
        QuietSubscriber inFlightSub = new QuietSubscriber();
        Ticket<String> inFlight = cache.request("d", (k, c) -> "vd", inFlightSub);
        check(inFlight.status() == Status.STARTED, "in-flight queued before trim");

        expect(IllegalArgumentException.class, () -> cache.trimToWeight(-1L));
        long trimmed = cache.trimToWeight(10L);
        check(trimmed == 20L && cache.stats().entries == 1 && cache.stats().weight == 10L
                && cache.peek("a") != null && cache.peek("b") == null && cache.peek("c") == null
                && evicted.equals(Arrays.asList("b:CAPACITY", "c:CAPACITY")),
                "trimToWeight evicts strictly in LRU order and returns evicted weight: " + trimmed + " " + evicted);

        // Zero-weight entry must also be evicted by clear() and trimToWeight(0).
        cache.computeNow("z", (k, c) -> "zero-value");
        check(cache.stats().entries == 2 && cache.stats().weight == 10L, "zero-weight entry resident");
        cache.clear();
        check(!cache.isClosed() && cache.stats().entries == 0 && cache.stats().weight == 0L
                && cache.peek("a") == null && cache.peek("z") == null
                && evicted.equals(Arrays.asList("b:CAPACITY", "c:CAPACITY", "a:CAPACITY", "z:CAPACITY")),
                "clear evicts all entries including zero-weight ones without closing");

        // In-flight work still runs and caches after clear().
        workers.runAll();
        owner.drain();
        check(inFlightSub.events.equals(Arrays.asList("ready:vd")) && "vd".equals(cache.peek("d")),
                "in-flight work survived clear() and published normally");

        // trimToWeight(0) also drops zero-weight entries.
        cache.clear();
        cache.computeNow("z2", (k, c) -> "zero-2");
        check(cache.trimToWeight(0L) == 0L && cache.stats().entries == 0 && cache.peek("z2") == null,
                "trimToWeight(0) evicts zero-weight entries");

        cache.close();
        check(cache.trimToWeight(0L) == 0L, "trimToWeight on closed cache is a safe no-op");
        cache.clear();
    }

    private static void flightCacheBuilderAndStatsEdgeCases() {
        ManualExecutor workers = new ManualExecutor();
        ManualPoster owner = new ManualPoster();
        expect(IllegalStateException.class, () ->
                FlightCache.<String, String>builder(workers, owner).maxWeight(Long.MAX_VALUE).build());
        FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner).build();
        check(cache.stats().toString().contains("listenerFailures=0"),
                "Stats.toString() reports listenerFailures");
        // Verify rejected tickets share zero-allocation singletons with null owner/subscription.
        cache.close();
        Ticket<String> r1 = cache.request("k", (k, c) -> "v", new QuietSubscriber());
        Ticket<String> r2 = cache.request("k", (k, c) -> "v", new QuietSubscriber());
        check(r1 == r2 && r1.status() == Status.REJECTED_CLOSED && !r1.cancel(),
                "REJECTED_CLOSED reuses immutable singleton ticket");
    }

    private static void bindingScopeClaimLeakAndCloseReentrancy() throws Exception {
        BindingScope scope = new BindingScope(1);
        scope.bind(new BindingEnvironment(1, 1));
        for (int i = 0; i < 5000; i++) {
            BindingScope.Claim claim = scope.claim("background");
            claim.close();
        }
        Field head = BindingScope.class.getDeclaredField("resourceHead");
        Field tail = BindingScope.class.getDeclaredField("resourceTail");
        head.setAccessible(true);
        tail.setAccessible(true);
        check(head.get(scope) == null && tail.get(scope) == null,
                "repeated claim/close cycles leave zero leaked nodes in BindingScope");

        // Reentrant Claim.close() must NOT sever the ResourceNode.prev chain to earlier own(r1) resources,
        // and lifecycle no-ops inside a scope.own() close callback must not throw.
        final int[] r1Released = new int[1];
        scope.own(new BindingScope.Releasable() {
            @Override public void release() { r1Released[0]++; }
        });
        final BindingScope.Claim bg = scope.claim("bg");
        final boolean[] results = new boolean[4];
        scope.own(new BindingScope.Releasable() {
            @Override public void release() {
                bg.close();
                results[0] = bg.isReleased();
                results[1] = !scope.suspend();
                results[2] = !scope.resume(new BindingEnvironment(2, 1));
                results[3] = !scope.updateEnvironment(new BindingEnvironment(2, 1));
            }
        });
        scope.close();
        check(r1Released[0] == 1 && results[0] && results[1] && results[2] && results[3] && bg.isReleased(),
                "earlier own(r1) is released after reentrant Claim.close() during BindingScope.close()");

        // Error thrown later during BindingScope.close() must be promoted over an earlier RuntimeException.
        BindingScope errScope = new BindingScope(2);
        errScope.bind(new BindingEnvironment(1, 1));
        final IllegalStateException runtimeEx = new IllegalStateException("first runtime");
        final OutOfMemoryError fatalErr = new OutOfMemoryError("fatal during close");
        errScope.own(() -> { throw fatalErr; });   // runs second in LIFO order
        errScope.own(() -> { throw runtimeEx; });  // runs first in LIFO order
        try {
            errScope.close();
            throw new AssertionError("expected Error promotion");
        } catch (OutOfMemoryError caught) {
            check(caught == fatalErr && caught.getSuppressed().length == 1 && caught.getSuppressed()[0] == runtimeEx,
                    "Fatal Error is promoted over earlier RuntimeException with RuntimeException suppressed");
        }
    }

    private static void slotBindingSameInstanceEnsureAndReentrancy() {
        final Object[] slotVal = new Object[1];
        final int[] releases = new int[1];
        final SlotBinding<?>[] holder = new SlotBinding<?>[1];
        final boolean[] sawNotBusy = new boolean[1];
        SlotBinding.Slot<Object> slot = new SlotBinding.Slot<Object>() {
            @Override public Object get() { return slotVal[0]; }
            @Override public void set(Object value) {
                slotVal[0] = value;
                // Reentrant close() triggered by host callback on clear must be idempotent.
                if (value == null && holder[0] != null) {
                    holder[0].close();
                }
            }
        };
        SlotBinding.Releaser<Object> releaser = new SlotBinding.Releaser<Object>() {
            @Override public void release(Object value) {
                releases[0]++;
                // Inspecting the binding from inside releaser must not throw "Reentrant slot operation".
                if (holder[0] != null) {
                    holder[0].isOwned();
                    holder[0].current();
                    sawNotBusy[0] = true;
                }
            }
        };
        SlotBinding<Object> binding = new SlotBinding<Object>(slot, "tok", releaser);
        holder[0] = binding;
        final Object first = new Object();
        check(binding.ensure(null, "s1", 1L, () -> first) == SlotBinding.Ensure.INSTALLED, "initial install");
        // Factory returns the ALREADY installed instance for a new spec: must NOT release 'first'!
        SlotBinding.Ensure same = binding.ensure(null, "s2", 2L, () -> first);
        check(same == SlotBinding.Ensure.REPLACED && releases[0] == 0
                && binding.isOwned() && binding.current() == first
                && "s2".equals(binding.appliedSpec()) && binding.environmentRevision() == 2L,
                "ensure() returning already-installed instance updates record without use-after-release");
        final Object second = new Object();
        check(binding.ensure(null, "s3", 3L, () -> second) == SlotBinding.Ensure.REPLACED
                && releases[0] == 1 && sawNotBusy[0] && binding.current() == second,
                "ensure() releases old instance after clearing busy flag");
        sawNotBusy[0] = false;
        binding.close();
        check(releases[0] == 2 && sawNotBusy[0] && slotVal[0] == null && !binding.isOwned(),
                "reentrant close() from slot.set(null) is idempotent and releases once after busy cleared");
    }

    private static void cornerRadiiNegativeZeroUnderflowAndNormalizeInto() {
        float[] radii = {10f, 10f, 10f, 10f, 10f, 10f, 10f, 10f};
        float[] negZeroW = CornerRadii.normalize(-0.0f, 100f, radii);
        float[] negZeroH = CornerRadii.normalize(100f, -0.0f, radii);
        boolean allCanonicalZero = true;
        for (int i = 0; i < 8; i++) {
            if (Float.floatToRawIntBits(negZeroW[i]) != 0 || Float.floatToRawIntBits(negZeroH[i]) != 0) {
                allCanonicalZero = false;
            }
        }
        check(allCanonicalZero, "-0.0f width/height produces canonical +0.0f radii");

        // Extreme aspect ratio pair where rx underflows to 0 after scaling while ry stays positive.
        float[] extreme = {Float.MIN_VALUE, 1e38f, 0f, 0f, 0f, 0f, 0f, 0f};
        float[] normExtreme = CornerRadii.normalize(100f, 100f, extreme);
        check(normExtreme[0] == 0f && normExtreme[1] == 0f,
                "single-axis post-scale underflow collapses degenerate corner pair to (0, 0)");

        // normalizeInto: distinct output leaves input unchanged; aliasing out==in matches normalize().
        float[] src = {80f, 20f, 80f, 20f, 5f, 6f, 7f, 8f};
        float[] expected = CornerRadii.normalize(100f, 100f, src);
        float[] out = new float[8];
        CornerRadii.normalizeInto(100f, 100f, src, out);
        check(Arrays.equals(expected, out) && src[0] == 80f, "normalizeInto matches normalize without mutating input");
        float[] aliased = src.clone();
        CornerRadii.normalizeInto(100f, 100f, aliased, aliased);
        check(Arrays.equals(expected, aliased), "normalizeInto supports out == radii aliasing");
        expect(IllegalArgumentException.class, () -> CornerRadii.normalizeInto(100f, 100f, src, null));
        expect(IllegalArgumentException.class, () -> CornerRadii.normalizeInto(100f, 100f, src, new float[4]));
    }

    private static void modelSpecsAndConvenienceFactories() {
        Length r12 = Length.dp(12f);
        ShapeSpec uniform1 = ShapeSpec.roundRect(r12);
        ShapeSpec uniform8 = ShapeSpec.roundRect(r12, r12, r12, r12, r12, r12, r12, r12);
        ShapeSpec nonUniform = ShapeSpec.roundRect(r12, r12, Length.dp(4f), r12, r12, r12, r12, r12);
        int expectedHash = 31 * ShapeSpec.Kind.ROUND_RECT.ordinal() + Arrays.hashCode(uniform1.radii());
        check(uniform1.uniformRadius().equals(r12) && uniform8.uniformRadius().equals(r12)
                && nonUniform.uniformRadius() == null
                && uniform1.equals(uniform8) && uniform1.hashCode() == expectedHash
                && uniform8.hashCode() == expectedHash
                && uniform1.radiusAt(7).equals(r12) && nonUniform.radiusAt(2).equals(Length.dp(4f))
                && ShapeSpec.rectangle().uniformRadius() == null && ShapeSpec.ellipse().uniformRadius() == null,
                "ShapeSpec uniformRadius/radiusAt and exact hashCode parity");
        expect(IndexOutOfBoundsException.class, () -> uniform1.radiusAt(-1));
        expect(IndexOutOfBoundsException.class, () -> uniform1.radiusAt(8));
        expect(IndexOutOfBoundsException.class, () -> ShapeSpec.rectangle().radiusAt(0));

        StrokeSpec stroke = new StrokeSpec(Length.dp(1f), 0x33000000);
        FillSpec fill = FillSpec.solid(0xFF112233);
        DrawingRecipe direct3 = DrawingRecipe.of(uniform1, fill, stroke);
        DrawingRecipe chained = DrawingRecipe.of(uniform1, fill).withStroke(stroke);
        check(direct3.equals(chained) && direct3.hashCode() == chained.hashCode()
                && direct3.withStroke(new StrokeSpec(Length.dp(1f), 0x33000000)) == direct3
                && direct3.withMetrics(LayoutMetrics.unspecified()) == direct3,
                "DrawingRecipe.of(3) parity and equal withStroke/withMetrics identity reuse");
        expect(NullPointerException.class, () -> direct3.withMetrics(null));

        // Linear gradient -0.0f stop canonicalization and solid/stateful/gradient equals.
        FillSpec g1 = FillSpec.linearGradient(0f, 0f, 1f, 0f, new int[] {1, 2}, new float[] {-0.0f, 1f});
        FillSpec g2 = FillSpec.linearGradient(0f, 0f, 1f, 0f, new int[] {1, 2}, new float[] {0.0f, 1f});
        check(g1.equals(g2) && g1.hashCode() == g2.hashCode()
                && Float.floatToRawIntBits(g1.stops()[0]) == 0,
                "FillSpec.linearGradient canonicalizes -0.0f stops in single pass");

        // StateColorList with LinkedList (non-RandomAccess) and empty list.
        LinkedList<StateSpec> linked = new LinkedList<StateSpec>();
        linked.add(new StateSpec(1));
        linked.add(new StateSpec(-2));
        StateColorList fromLinked = new StateColorList(linked, new int[] {10, 20});
        StateColorList fromArray = new StateColorList(Arrays.asList(new StateSpec(1), new StateSpec(-2)), new int[] {10, 20});
        int expectedListHash = 31 * linked.hashCode() + Arrays.hashCode(new int[] {10, 20});
        check(fromLinked.equals(fromArray) && fromLinked.hashCode() == expectedListHash
                && new StateColorList(Collections.<StateSpec>emptyList(), new int[0]).size() == 0,
                "StateColorList flat array preserves exact List.hashCode() and non-RandomAccess support");
    }

    private static void stateMatcherAllModesAndBitBoundaries() throws Exception {
        // 1. K=16 exercising bit 15 (0x8000) to guarantee unsigned char mask without sign extension.
        int[] ids16 = new int[16];
        List<StateSpec> specs16 = new ArrayList<StateSpec>();
        for (int i = 0; i < 16; i++) {
            ids16[i] = 0x01010090 + i;
            specs16.add(new StateSpec(ids16[i]));
        }
        StateColorList rules16 = new StateColorList(specs16, new int[16]);
        StateMatcher.PreparedMatcher m16 = StateMatcher.prepare(rules16);
        check(m16.matchIndex(new int[] {ids16[15], 0}) == 15
                && m16.matchIndex(new int[] {ids16[0], ids16[15], 0}) == 0
                && m16.matchIndex(new int[] {0}) == -1,
                "K=16 handles bit 15 (0x8000) without sign extension");

        // 2. K=64 (64-bit bitmask fallback with table == null) exercising bit 63 (1L << 63).
        int[] ids64 = new int[64];
        List<StateSpec> specs64 = new ArrayList<StateSpec>();
        for (int i = 0; i < 64; i++) {
            ids64[i] = 0x7f010000 + i * 37;
            specs64.add(new StateSpec(ids64[i], -ids64[(i + 1) % 64]));
        }
        specs64.add(new StateSpec());
        StateColorList rules64 = new StateColorList(specs64, new int[65]);
        StateMatcher.PreparedMatcher m64 = StateMatcher.prepare(rules64);
        Field tableField = StateMatcher.PreparedMatcher.class.getDeclaredField("table");
        tableField.setAccessible(true);
        check(tableField.get(m64) == null
                && m64.matchIndex(new int[] {ids64[63], 0}) == 63
                && m64.matchIndex(new int[] {ids64[63], ids64[0], 0}) == 0
                && m64.matchIndex(new int[] {0}) == 64,
                "K=64 uses 64-bit bitmask fallback with bit 63 intact and table == null");

        // 3. K=65 (exceeds 64-bit bitmask -> direct fallback) matches direct exactly.
        List<StateSpec> specs65 = new ArrayList<StateSpec>(specs64.subList(0, 64));
        specs65.add(new StateSpec(0x7f099999));
        StateColorList rules65 = new StateColorList(specs65, new int[65]);
        StateMatcher.PreparedMatcher m65 = StateMatcher.prepare(rules65);
        check(m65.matchIndex(new int[] {0x7f099999, 0}) == 64
                && m65.matchIndex(new int[] {0}) == -1,
                "K=65 delegates to direct matching cleanly");

        // 4. Budget-exceeded K=16, R=65 with contradictory rules + wildcard.
        List<StateSpec> budgetSpecs = new ArrayList<StateSpec>();
        for (int i = 0; i < 64; i++) {
            budgetSpecs.add(new StateSpec(ids16[i & 15], -ids16[i & 15]));
        }
        budgetSpecs.add(new StateSpec());
        StateColorList budgetRules = new StateColorList(budgetSpecs, new int[65]);
        StateMatcher.PreparedMatcher mBudget = StateMatcher.prepare(budgetRules);
        StateMatcherCache cache = new StateMatcherCache(1L << 20);
        check(tableField.get(mBudget) == null
                && mBudget.matchIndex(new int[] {ids16[0], 0}) == 64
                && mBudget.matchIndex(new int[] {0}) == 64
                && cache.acquire(budgetRules) == null && cache.size() == 0,
                "over-budget contradictory rules prune to O(1) bitmask constant while staying uncached");

        // 5. >MAX_TABLE_RULES (>32767) early-rejects in StateMatcherCache without caching, and
        // growable buildBitmaskPlan handles >64 live rules + early wildcard accurately.
        int overLimit = Short.MAX_VALUE + 2;
        List<StateSpec> hugeSpecs = new ArrayList<StateSpec>(overLimit);
        int[] hugeColors = new int[overLimit];
        for (int i = 0; i < 100; i++) {
            hugeSpecs.add(new StateSpec(0x01010000 + (i % 20)));
            hugeColors[i] = i;
        }
        hugeSpecs.add(new StateSpec()); // early wildcard at index 100
        hugeColors[100] = 100;
        for (int i = 101; i < overLimit; i++) {
            hugeSpecs.add(new StateSpec(0x01020000 + (i % 10)));
            hugeColors[i] = i;
        }
        StateColorList hugeRules = new StateColorList(hugeSpecs, hugeColors);
        StateMatcher.PreparedMatcher mHuge = StateMatcher.prepare(hugeRules);
        check(cache.acquire(hugeRules) == null && cache.size() == 0
                && tableField.get(mHuge) == null
                && mHuge.matchIndex(new int[] {0x01010000 + 19, 0}) == 19
                && mHuge.matchIndex(new int[] {0x01020000, 0}) == 100,
                "huge rule lists early-reject in cache and compile accurately with growable bitmask buffers");
    }

    private static void flightCacheMergedTicketChainAndCleanup() throws Exception {
        ManualExecutor workers = new ManualExecutor();
        ManualPoster owner = new ManualPoster();
        FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner).build();

        QuietSubscriber s1 = new QuietSubscriber();
        QuietSubscriber s2 = new QuietSubscriber();
        QuietSubscriber s3 = new QuietSubscriber();
        QuietSubscriber s4 = new QuietSubscriber();
        Ticket<String> t1 = cache.request("k", (k, c) -> "val", s1);
        Ticket<String> t2 = cache.request("k", (k, c) -> "val", s2);
        Ticket<String> t3 = cache.request("k", (k, c) -> "val", s3);
        Ticket<String> t4 = cache.request("k", (k, c) -> "val", s4);
        check(t1.status() == Status.STARTED && t2.status() == Status.JOINED
                && t3.status() == Status.JOINED && t4.status() == Status.JOINED,
                "four subscribers share one flight via merged Ticket nodes");

        // Cancel middle and head nodes to exercise doubly-linked unlink across all positions.
        check(t2.cancel() && !t2.cancel() && t1.cancel(),
                "cancelling middle and head tickets succeeds once each");
        Field prevOrValue = Ticket.class.getDeclaredField("prevOrValue");
        Field nextField = Ticket.class.getDeclaredField("next");
        Field flightField = Ticket.class.getDeclaredField("flight");
        Field subscriberField = Ticket.class.getDeclaredField("subscriber");
        prevOrValue.setAccessible(true);
        nextField.setAccessible(true);
        flightField.setAccessible(true);
        subscriberField.setAccessible(true);
        check(prevOrValue.get(t1) == null && nextField.get(t1) == null
                && flightField.get(t1) == null && subscriberField.get(t1) == null
                && prevOrValue.get(t2) == null && nextField.get(t2) == null
                && flightField.get(t2) == null && subscriberField.get(t2) == null,
                "cancelled tickets immediately clear prevOrValue, next, flight and subscriber");

        workers.runAll();
        owner.drain();
        check(s1.events.isEmpty() && s2.events.isEmpty()
                && s3.events.equals(Collections.singletonList("ready:val"))
                && s4.events.equals(Collections.singletonList("ready:val")),
                "remaining subscribers receive delivery in FIFO order");
        check(prevOrValue.get(t3) == null && nextField.get(t3) == null
                && flightField.get(t3) == null && subscriberField.get(t3) == null
                && prevOrValue.get(t4) == null && nextField.get(t4) == null
                && flightField.get(t4) == null && subscriberField.get(t4) == null,
                "completed tickets clear prevOrValue, next, flight and subscriber");
        Ticket<String> ready = cache.request("k", (k, c) -> "unused", new QuietSubscriber());
        check(ready.status() == Status.READY && "val".equals(ready.value()) && !ready.cancel(),
                "READY ticket stores cached value in prevOrValue and cancel returns false");
        cache.close();
    }

    private static void bindingScopeEpochSnapshotAndErrorHardening() throws Exception {
        BindingEnvironment env1 = new BindingEnvironment(1, 0);
        BindingEnvironment env2 = new BindingEnvironment(2, 0);
        BindingScope scopeA = new BindingScope(7);
        BindingScope scopeB = new BindingScope(7);
        scopeA.bind(env1);
        scopeB.bind(env1);

        io.github.jichuo1.meguviz.drawable.binding.RequestStamp a1 = scopeA.begin("k");
        io.github.jichuo1.meguviz.drawable.binding.RequestStamp a2 = scopeA.begin("k");
        io.github.jichuo1.meguviz.drawable.binding.RequestStamp foreign = scopeB.begin("k");
        Field snapField = io.github.jichuo1.meguviz.drawable.binding.RequestStamp.class.getDeclaredField("snapshot");
        snapField.setAccessible(true);
        check(snapField.get(a1) == snapField.get(a2) && snapField.get(a1) != snapField.get(foreign),
                "same-epoch stamps share one immutable EpochSnapshot while distinct scopes differ");

        SlotBinding.Releaser<String> noopRelease = v -> {};
        check(scopeA.commit(foreign, "r", v -> true, noopRelease) == BindingScope.CommitOutcome.FOREIGN,
                "foreign stamp retains FOREIGN precedence over bound scope");
        check(scopeA.commit(a1, "r", v -> true, noopRelease) == BindingScope.CommitOutcome.STALE,
                "superseded stamp in same snapshot is STALE");
        check(scopeA.commit(a2, "r", v -> true, noopRelease) == BindingScope.CommitOutcome.COMMITTED,
                "latest stamp commits via snapshot fast path");

        io.github.jichuo1.meguviz.drawable.binding.RequestStamp beforeEnv = scopeA.begin("k");
        scopeA.updateEnvironment(env2);
        io.github.jichuo1.meguviz.drawable.binding.RequestStamp afterEnv = scopeA.begin("k");
        check(snapField.get(beforeEnv) != snapField.get(afterEnv)
                && scopeA.commit(beforeEnv, "r", v -> true, noopRelease) == BindingScope.CommitOutcome.STALE,
                "environment change rotates EpochSnapshot and invalidates old stamp");

        // Self-suppression guard: installer and releaser throwing the exact same instance must not fail with IAE.
        final RuntimeException sameBoom = new IllegalStateException("same-boom");
        try {
            scopeA.commit(afterEnv, "r", v -> { throw sameBoom; }, v -> { throw sameBoom; });
            throw new AssertionError("expected sameBoom");
        } catch (IllegalStateException caught) {
            check(caught == sameBoom && caught.getSuppressed().length == 0,
                    "releaseAfterFailure guards against self-suppression");
        }

        // Fatal Error promotion: releaser throwing LinkageError promotes over installer RuntimeException.
        io.github.jichuo1.meguviz.drawable.binding.RequestStamp fatalStamp = scopeA.begin("k");
        final RuntimeException primary = new IllegalStateException("install-boom");
        final LinkageError fatal = new LinkageError("release-fatal");
        try {
            scopeA.commit(fatalStamp, "r", v -> { throw primary; }, v -> { throw fatal; });
            throw new AssertionError("expected fatal LinkageError");
        } catch (LinkageError caught) {
            check(caught == fatal && caught.getSuppressed().length == 1 && caught.getSuppressed()[0] == primary,
                    "releaseAfterFailure promotes fatal Error over installer RuntimeException");
        }
        scopeA.close();
        scopeB.close();
    }

    private static void spiNullIdAndThrowingFactory() {
        ShapeProviderDescriptor desc = new ShapeProviderDescriptor("test.shape.ok", 1, 1, "1.0", 8,
                Collections.<String>emptyList());
        ShapeProviderFactory triangle = () -> (req, out) -> {
            out.vertex(0, 0);
            out.vertex(1, 0);
            out.vertex(0, 1);
        };
        ShapeProviderRegistry registry = new ShapeProviderRegistry.Builder(2, 8)
                .register(desc, triangle).snapshot(1);
        expect(IllegalArgumentException.class, () -> registry.contains(null));
        expect(IllegalArgumentException.class, () -> registry.descriptor(null));
        expect(IllegalArgumentException.class, () -> registry.prepare(null, new ShapeRequest()));
        expect(IllegalArgumentException.class, () -> registry.prepareWithFallback(null, new ShapeRequest()));

        List<String> failures = ShapeProviderConformance.check(desc, () -> {
            throw new IllegalStateException("factory boom");
        }, Arrays.asList(new ShapeRequest()));
        check(failures.size() == 1 && failures.get(0).contains("factory boom"),
                "conformance reports throwing factory instead of propagating: " + failures);
    }

    private static void stateMatcherCacheZeroAllocHitTrimAndClear() throws Exception {
        StateMatcherCache cache = new StateMatcherCache(1L << 20);
        int pressed = 0x01010000;
        int focused = 0x01010001;
        int checked = 0x01010002;
        StateColorList a = new StateColorList(
                Arrays.asList(new StateSpec(pressed), new StateSpec(-pressed)),
                new int[] { 0xFF111111, 0xFF222222 });
        StateColorList aDiffColors = new StateColorList(
                Arrays.asList(new StateSpec(pressed), new StateSpec(-pressed)),
                new int[] { 0xFF333333, 0xFF444444 });
        StateColorList b = new StateColorList(
                Arrays.asList(new StateSpec(focused), new StateSpec(-focused)),
                new int[] { 0xFF111111, 0xFF222222 });
        StateColorList c = new StateColorList(
                Arrays.asList(new StateSpec(checked), new StateSpec(-checked)),
                new int[] { 0xFF111111, 0xFF222222 });

        StateMatcher.PreparedMatcher mA = cache.acquire(a);
        check(mA != null && mA == cache.acquire(aDiffColors),
                "StateMatcherCache hit returns identical matcher for equal specs with distinct colors");

        // Verify reusable probeKey clears outbound reference after hit/miss.
        Field probeKeyField = StateMatcherCache.class.getDeclaredField("probeKey");
        probeKeyField.setAccessible(true);
        Object probeKey = probeKeyField.get(cache);
        Field probeRulesField = probeKey.getClass().getDeclaredField("probeRules");
        Field probeLengthField = probeKey.getClass().getDeclaredField("length");
        probeRulesField.setAccessible(true);
        probeLengthField.setAccessible(true);
        check(probeRulesField.get(probeKey) == null && probeLengthField.getInt(probeKey) == 0,
                "StateMatcherCache clears reusable probeKey after acquire");

        // Verify 0 B/op on warm cache hit via public com.sun.management.ThreadMXBean when available.
        Object threadBean = java.lang.management.ManagementFactory.getThreadMXBean();
        java.lang.reflect.Method allocMethod = null;
        try {
            Class<?> sunBean = Class.forName("com.sun.management.ThreadMXBean");
            if (sunBean.isInstance(threadBean)) {
                allocMethod = sunBean.getMethod("getThreadAllocatedBytes", long.class);
            }
        } catch (Throwable ignored) {
            allocMethod = null;
        }
        if (allocMethod != null) {
            Object[] invokeArgs = new Object[] { Long.valueOf(Thread.currentThread().getId()) };
            for (int i = 0; i < 4000; i++) {
                if (cache.acquire(aDiffColors) != mA) throw new AssertionError("unexpected miss");
            }
            // Measure reflective invoke overhead (boxed Long return) once after warmup.
            long baseline = Long.MAX_VALUE;
            for (int round = 0; round < 5; round++) {
                long t0 = ((Long) allocMethod.invoke(threadBean, invokeArgs)).longValue();
                long t1 = ((Long) allocMethod.invoke(threadBean, invokeArgs)).longValue();
                long d = t1 - t0;
                if (d < baseline) baseline = d;
            }
            long minDelta = Long.MAX_VALUE;
            for (int round = 0; round < 5; round++) {
                long before = ((Long) allocMethod.invoke(threadBean, invokeArgs)).longValue();
                for (int i = 0; i < 1000; i++) {
                    if (cache.acquire(aDiffColors) != mA) throw new AssertionError("unexpected miss");
                }
                long after = ((Long) allocMethod.invoke(threadBean, invokeArgs)).longValue();
                long delta = (after - before) - baseline;
                if (delta < minDelta) minDelta = delta;
                if (minDelta <= 0L) break;
            }
            check(minDelta == 0L, "StateMatcherCache warm hit must allocate 0 B/op, observed minDelta=" + minDelta
                    + " (baseline=" + baseline + ")");
        }

        // Verify retainedBytes increases with more conditions per StateSpec for the same distinct IDs.
        StateMatcherCache wSmall = new StateMatcherCache(1L << 20);
        StateMatcherCache wLarge = new StateMatcherCache(1L << 20);
        wSmall.acquire(new StateColorList(
                Arrays.asList(new StateSpec(pressed), new StateSpec(-pressed)),
                new int[] { 1, 2 }));
        wLarge.acquire(new StateColorList(
                Arrays.asList(
                        new StateSpec(pressed, pressed, pressed, pressed),
                        new StateSpec(-pressed, -pressed, -pressed, -pressed)),
                new int[] { 1, 2 }));
        check(wLarge.weight() > wSmall.weight(),
                "StateMatcherCache retainedBytes accounts for StateSpec.conditions int[] length");

        // Verify trimToWeight(long) LRU order, return value, negative guard, and map rebuild on 0/clear.
        expect(IllegalArgumentException.class, () -> cache.trimToWeight(-1L));
        long oneCost = cache.weight();
        StateMatcher.PreparedMatcher mB = cache.acquire(b);
        StateMatcher.PreparedMatcher mC = cache.acquire(c);
        check(cache.size() == 3 && cache.weight() == oneCost * 3L, "three equal-shaped entries cached");
        // Touch a so LRU order is b (oldest), c, a (newest).
        check(cache.acquire(a) == mA, "touching a makes it MRU");
        check(cache.trimToWeight(cache.weight()) == 0L && cache.size() == 3,
                "trimToWeight at current weight is a no-op");
        long evicted = cache.trimToWeight(oneCost * 2L);
        check(evicted == oneCost && cache.size() == 2 && cache.weight() == oneCost * 2L,
                "trimToWeight evicts single LRU entry and returns exact weight");
        // a and c survive; b was evicted so re-acquiring b builds a fresh PreparedMatcher.
        check(cache.acquire(a) == mA && cache.acquire(c) == mC && cache.acquire(b) != mB,
                "LRU entry b was evicted while MRU entries a and c survived");

        Field mapField = StateMatcherCache.class.getDeclaredField("cache");
        mapField.setAccessible(true);
        Object mapBeforeTrimZero = mapField.get(cache);
        long totalBefore = cache.weight();
        long reclaimedAll = cache.trimToWeight(0L);
        Object mapAfterTrimZero = mapField.get(cache);
        check(reclaimedAll == totalBefore && cache.size() == 0 && cache.weight() == 0L
                && mapAfterTrimZero != mapBeforeTrimZero,
                "trimToWeight(0) clears all entries and rebuilds compact LinkedHashMap");

        cache.acquire(a);
        Object mapBeforeClear = mapField.get(cache);
        cache.clear();
        Object mapAfterClear = mapField.get(cache);
        check(cache.size() == 0 && cache.weight() == 0L && mapAfterClear != mapBeforeClear,
                "clear() drops all entries and rebuilds compact LinkedHashMap");
    }

    private static void flightCacheFatalErrorsTerminalOwnerAndDrainShrink() throws Exception {
        Field ownerField = Ticket.class.getDeclaredField("owner");
        Field subField = Ticket.class.getDeclaredField("subscriber");
        Field flightField = Ticket.class.getDeclaredField("flight");
        Field scratchField = FlightCache.class.getDeclaredField("drainScratch");
        Field accessField = FlightCache.class.getDeclaredField("drainAccess");
        ownerField.setAccessible(true);
        subField.setAccessible(true);
        flightField.setAccessible(true);
        scratchField.setAccessible(true);
        accessField.setAccessible(true);

        // 1. Producer fatal Error: run() rethrows exact fatal Error, drops all ticket refs, no subscriber delivery.
        {
            ManualExecutor workers = new ManualExecutor();
            ManualPoster owner = new ManualPoster();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner).build();
            QuietSubscriber s1 = new QuietSubscriber();
            QuietSubscriber s2 = new QuietSubscriber();
            final LinkageError fatal = new LinkageError("producer-fatal");
            Ticket<String> t1 = cache.request("k", (k, c) -> { throw fatal; }, s1);
            Ticket<String> t2 = cache.request("k", (k, c) -> "unused", s2);
            try {
                workers.runAll();
                throw new AssertionError("expected fatal LinkageError from run()");
            } catch (LinkageError caught) {
                check(caught == fatal, "FlightCache.run rethrows exact fatal Error from producer");
            }
            owner.drain();
            check(s1.events.isEmpty() && s2.events.isEmpty()
                    && cache.stats().flights == 0 && cache.stats().failures == 1
                    && ownerField.get(t1) == null && subField.get(t1) == null && flightField.get(t1) == null
                    && ownerField.get(t2) == null && subField.get(t2) == null && flightField.get(t2) == null,
                    "fatal producer Error releases all joined tickets including owner=null without delivering");
            cache.close();
        }

        // 2. OwnerPoster.post() fatal Error: deliverAll() rethrows fatal Error and releases remaining chain.
        {
            ManualExecutor workers = new ManualExecutor();
            final LinkageError posterFatal = new LinkageError("poster-fatal");
            FlightCache.OwnerPoster fatalPoster = task -> { throw posterFatal; };
            FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, fatalPoster).build();
            Ticket<String> t1 = cache.request("k", (k, c) -> "val", new QuietSubscriber());
            Ticket<String> t2 = cache.request("k", (k, c) -> "val", new QuietSubscriber());
            try {
                workers.runAll();
                throw new AssertionError("expected fatal LinkageError from deliverAll()");
            } catch (LinkageError caught) {
                check(caught == posterFatal, "FlightCache.deliverAll rethrows fatal Error from OwnerPoster.post");
            }
            check(ownerField.get(t1) == null && subField.get(t1) == null && flightField.get(t1) == null
                    && ownerField.get(t2) == null && subField.get(t2) == null && flightField.get(t2) == null,
                    "deliverAll fatal Error releases both failing and remaining tickets in chain");
            cache.close();
        }

        // 3. EvictionListener fatal Error: notifyEvicted() rethrows fatal Error while swallowing non-fatal.
        {
            ManualExecutor workers = new ManualExecutor();
            ManualPoster owner = new ManualPoster();
            final AtomicReference<Throwable> toThrow = new AtomicReference<Throwable>();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner)
                    .maxEntries(1)
                    .evictionListener((k, v, r) -> {
                        Throwable t = toThrow.get();
                        if (t instanceof Error) throw (Error) t;
                        if (t instanceof RuntimeException) throw (RuntimeException) t;
                    })
                    .build();
            cache.computeNow("k1", (k, c) -> "v1");
            toThrow.set(new AssertionError("non-fatal-eviction"));
            cache.computeNow("k2", (k, c) -> "v2");
            check(cache.stats().listenerFailures == 1,
                    "non-fatal AssertionError in eviction listener is isolated and counted");
            final LinkageError evictFatal = new LinkageError("evict-fatal");
            toThrow.set(evictFatal);
            try {
                cache.computeNow("k3", (k, c) -> "v3");
                throw new AssertionError("expected fatal LinkageError from notifyEvicted");
            } catch (LinkageError caught) {
                check(caught == evictFatal, "FlightCache.notifyEvicted rethrows fatal Error");
            }
            toThrow.set(null);
            cache.close();
        }

        // 4. Terminal Ticket.owner == null across every terminal state (including refused cancel contract).
        {
            ManualExecutor workers = new ManualExecutor();
            ManualPoster poster = new ManualPoster();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, poster)
                    .maxFlights(2).build();
            Ticket<String> started = cache.request("a", (k, c) -> "va", new QuietSubscriber());
            Ticket<String> joined = cache.request("a", (k, c) -> "va", new QuietSubscriber());
            Ticket<String> cancelled = cache.request("b", (k, c) -> "vb", new QuietSubscriber());
            Ticket<String> rejectedCap = cache.request("c", (k, c) -> "vc", new QuietSubscriber());
            check(ownerField.get(started) == cache && ownerField.get(joined) == cache,
                    "in-flight tickets reference owning cache");
            check(cancelled.cancel() && ownerField.get(cancelled) == null && !cancelled.cancel(),
                    "cancelled ticket clears owner=null immediately");
            check(rejectedCap.status() == Status.REJECTED_CAPACITY && ownerField.get(rejectedCap) == null,
                    "rejected ticket has owner=null");
            workers.runAll();
            poster.drain();
            Ticket<String> ready = cache.request("a", (k, c) -> "va", new QuietSubscriber());
            check(ownerField.get(started) == null && !started.cancel()
                    && ownerField.get(joined) == null && !joined.cancel()
                    && ready.status() == Status.READY && ownerField.get(ready) == null,
                    "completed STARTED/JOINED and READY tickets all have owner=null");

            // Refused poster delivery: owner==null AND first cancel() still returns true, second returns false.
            ManualExecutor w3 = new ManualExecutor();
            FlightCache<String, String> c3 = FlightCache.<String, String>builder(w3, task -> false).build();
            Ticket<String> refused = c3.request("r", (k, c) -> "vr", new QuietSubscriber());
            w3.runAll();
            check(ownerField.get(refused) == null && refused.cancel() && !refused.cancel(),
                    "refused delivery clears owner=null while preserving first-cancel==true contract");

            // Closed cache clears queued ticket owner=null and cancel returns false.
            Ticket<String> closedQueued = cache.request("queued", (k, c) -> "vq", new QuietSubscriber());
            cache.close();
            Ticket<String> rejectedClosed = cache.request("queued2", (k, c) -> "vq2", new QuietSubscriber());
            check(ownerField.get(closedQueued) == null && !closedQueued.cancel()
                    && rejectedClosed.status() == Status.REJECTED_CLOSED && ownerField.get(rejectedClosed) == null,
                    "closed cache clears queued ticket owner=null and rejected closed ticket has owner=null");
            c3.close();
        }

        // 5. High-water drainScratch / drainAccess growth, hysteresis shrink, trimToWeight(0), and close().
        {
            ManualExecutor workers = new ManualExecutor();
            ManualPoster owner = new ManualPoster();
            FlightCache<String, String> cache = FlightCache.<String, String>builder(workers, owner)
                    .maxEntries(128).build();
            for (int i = 0; i < 40; i++) {
                final String key = "k" + i;
                cache.computeNow(key, (k, c) -> "v" + k);
            }
            // Touch all 40 entries to grow drainScratch/drainAccess beyond initial cap (16).
            for (int i = 0; i < 40; i++) {
                cache.peek("k" + i);
            }
            cache.computeNow("trigger-grow", (k, c) -> "vg");
            int grownScratch = ((Object[]) scratchField.get(cache)).length;
            int grownAccess = ((long[]) accessField.get(cache)).length;
            check(grownScratch >= 40 && grownAccess == grownScratch,
                    "burst touches grow drainScratch/drainAccess above initial 16 (got " + grownScratch + ")");

            // Sustained low-utilization drains shrink buffers step-by-step back down to 16.
            for (int round = 0; round < 32; round++) {
                cache.peek("k0");
                cache.computeNow("low-" + round, (k, c) -> "vl");
            }
            int shrunkScratch = ((Object[]) scratchField.get(cache)).length;
            int shrunkAccess = ((long[]) accessField.get(cache)).length;
            check(shrunkScratch == 16 && shrunkAccess == 16,
                    "sustained low-utilization drains hysteresis-shrink buffers back to 16 (got " + shrunkScratch + ")");

            // Re-grow and verify trimToWeight(0) resets buffers to 16 EVEN when >16 touches are pending.
            for (int i = 0; i < 40; i++) {
                cache.peek("k" + i);
            }
            cache.trimToWeight(0L);
            check(((Object[]) scratchField.get(cache)).length == 16
                    && ((long[]) accessField.get(cache)).length == 16
                    && cache.stats().entries == 0,
                    "trimToWeight(0) resets drainScratch/drainAccess to 16 even with >16 pending touches");

            // Re-populate, grow again, and verify close() resets buffers to 16.
            for (int i = 0; i < 40; i++) {
                final String key = "c" + i;
                cache.computeNow(key, (k, c) -> "vc" + k);
            }
            for (int i = 0; i < 40; i++) {
                cache.peek("c" + i);
            }
            cache.computeNow("trigger-close-grow", (k, c) -> "vcg");
            check(((Object[]) scratchField.get(cache)).length >= 40, "buffers grew before close");
            cache.close();
            check(((Object[]) scratchField.get(cache)).length == 16
                    && ((long[]) accessField.get(cache)).length == 16,
                    "close() resets drainScratch/drainAccess to 16");
        }
    }

    private static void bindingScopeSlotEarlyCloseReleasesKey() throws Exception {
        BindingScope scope = new BindingScope(1);
        scope.bind(new BindingEnvironment(1, 0));
        final String[] holder = { null };
        SlotBinding.Slot<String> hostSlot = new SlotBinding.Slot<String>() {
            @Override public String get() { return holder[0]; }
            @Override public void set(String value) { holder[0] = value; }
        };

        SlotBinding<String> first = scope.slot("bg", hostSlot, v -> {});
        expect(IllegalArgumentException.class, () -> scope.slot("bg", hostSlot, v -> {}));
        expect(IllegalArgumentException.class, () -> scope.claim("bg"));

        // Early close releases the key immediately so both slot() and claim() can reuse it.
        first.close();
        BindingScope.Claim claim = scope.claim("bg");
        claim.close();
        SlotBinding<String> second = scope.slot("bg", hostSlot, v -> {});
        second.close();

        // Repeated >32 slot create/close cycles never hit MAX_SLOTS=32 and leave resource list empty.
        for (int i = 0; i < 40; i++) {
            SlotBinding<String> cycle = scope.slot("slot-" + i, hostSlot, v -> {});
            cycle.close();
        }
        Field headField = BindingScope.class.getDeclaredField("resourceHead");
        Field tailField = BindingScope.class.getDeclaredField("resourceTail");
        headField.setAccessible(true);
        tailField.setAccessible(true);
        check(headField.get(scope) == null && tailField.get(scope) == null,
                "early-closed slots unlink from BindingScope resource list and return claimed keys");

        // Early close still returns the claimed key even if slot.set(null) or releaser throws.
        final boolean[] throwOnClear = { false };
        SlotBinding.Slot<String> failingSlot = new SlotBinding.Slot<String>() {
            private String current;
            @Override public String get() { return current; }
            @Override public void set(String value) {
                if (value == null && throwOnClear[0]) {
                    throw new IllegalStateException("clear-boom");
                }
                current = value;
            }
        };
        SlotBinding<String> throwing = scope.slot("faulty", failingSlot, v -> {});
        throwing.install(null, "v1");
        throwOnClear[0] = true;
        expect(IllegalStateException.class, throwing::close);
        SlotBinding<String> reclaimed = scope.slot("faulty", hostSlot, v -> {});
        reclaimed.close();
        scope.close();
    }

    private static void shapeSpecFourArgAndSpiEqualityAndDiagnostics() {
        // ShapeSpec.roundRect(4-arg): equal corners collapse to uniform; distinct corners match 8-arg.
        Length r12 = Length.dp(12f);
        Length r4 = Length.dp(4f);
        Length r8 = Length.px(8f);
        Length r0 = Length.px(0f);
        ShapeSpec uniform4 = ShapeSpec.roundRect(r12, r12, r12, r12);
        ShapeSpec uniform1 = ShapeSpec.roundRect(r12);
        check(uniform4.uniformRadius() != null && uniform4.equals(uniform1)
                && uniform4.hashCode() == uniform1.hashCode(),
                "4-arg roundRect with equal corners collapses to uniform fast path");

        ShapeSpec asym4 = ShapeSpec.roundRect(r12, r4, r8, r0);
        ShapeSpec asym8 = ShapeSpec.roundRect(r12, r12, r4, r4, r8, r8, r0, r0);
        check(asym4.uniformRadius() == null && asym4.equals(asym8)
                && asym4.hashCode() == asym8.hashCode()
                && asym4.radiusAt(0).equals(r12) && asym4.radiusAt(1).equals(r12)
                && asym4.radiusAt(2).equals(r4) && asym4.radiusAt(3).equals(r4)
                && asym4.radiusAt(4).equals(r8) && asym4.radiusAt(5).equals(r8)
                && asym4.radiusAt(6).equals(r0) && asym4.radiusAt(7).equals(r0),
                "4-arg roundRect with distinct corners matches 8-arg layout and hashCode");

        expect(NullPointerException.class, () -> ShapeSpec.roundRect(null, r4, r8, r0));
        expect(NullPointerException.class, () -> ShapeSpec.roundRect(r12, null, r8, r0));
        expect(NullPointerException.class, () -> ShapeSpec.roundRect(r12, r4, null, r0));
        expect(NullPointerException.class, () -> ShapeSpec.roundRect(r12, r4, r8, null));
        expect(IllegalArgumentException.class, () -> ShapeSpec.roundRect(Length.dp(-1f), r4, r8, r0));
        expect(IllegalArgumentException.class, () -> ShapeSpec.roundRect(r12, Length.px(-0.5f), r8, r0));

        // ShapeRequest: -0.0f normalization + equals/hashCode + descriptive non-finite error.
        ShapeRequest negZero = new ShapeRequest(-0.0f, 1.5f, -0.0f);
        ShapeRequest posZero = new ShapeRequest(0.0f, 1.5f, 0.0f);
        ShapeRequest otherReq = new ShapeRequest(0.0f, 2.5f, 0.0f);
        check(Float.floatToRawIntBits(negZero.parameterAt(0)) == 0
                && Float.floatToRawIntBits(negZero.parameterAt(2)) == 0
                && negZero.equals(posZero) && negZero.hashCode() == posZero.hashCode()
                && !negZero.equals(otherReq) && !negZero.equals(new ShapeRequest(0.0f)),
                "ShapeRequest normalizes -0.0f and implements structural equals/hashCode");
        try {
            new ShapeRequest(1f, Float.NaN);
            throw new AssertionError("expected IllegalArgumentException for NaN parameter");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null && expected.getMessage().contains("1"),
                    "ShapeRequest non-finite error identifies parameter index");
        }

        // ShapeProviderDescriptor: structural equals/hashCode across all fields.
        ShapeProviderDescriptor d1 = new ShapeProviderDescriptor(
                "acme.shape.cut", 1, 1, "1.2.3", 16,
                Collections.singletonList("acme.dep.base"),
                Collections.singleton("acme.cap.clip"),
                Collections.singletonList("acme.shape.fallback"));
        ShapeProviderDescriptor d2 = new ShapeProviderDescriptor(
                "acme.shape.cut", 1, 1, "1.2.3", 16,
                Collections.singletonList("acme.dep.base"),
                Collections.singleton("acme.cap.clip"),
                Collections.singletonList("acme.shape.fallback"));
        ShapeProviderDescriptor dDiff = new ShapeProviderDescriptor(
                "acme.shape.cut", 1, 1, "1.2.4", 16,
                Collections.singletonList("acme.dep.base"),
                Collections.singleton("acme.cap.clip"),
                Collections.singletonList("acme.shape.fallback"));
        check(d1.equals(d2) && d1.hashCode() == d2.hashCode() && !d1.equals(dDiff),
                "ShapeProviderDescriptor implements structural equals and hashCode");

        // ShapeProviderRegistry Plan bounds error has non-empty descriptive message.
        ShapeProviderDescriptor triDesc = new ShapeProviderDescriptor(
                "acme.shape.tri", 1, 1, "1.0", 8, Collections.<String>emptyList());
        ShapeProviderRegistry reg = new ShapeProviderRegistry.Builder(2, 8)
                .register(triDesc, () -> (req, out) -> {
                    out.vertex(0f, 0f);
                    out.vertex(1f, 0f);
                    out.vertex(0f, 1f);
                }).snapshot(1);
        io.github.jichuo1.meguviz.drawable.spi.ShapePlanView plan = reg.prepare("acme.shape.tri", new ShapeRequest());
        try {
            plan.xAt(3);
            throw new AssertionError("expected IndexOutOfBoundsException");
        } catch (IndexOutOfBoundsException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isEmpty(),
                    "ShapePlanView out-of-range xAt() throws descriptive IndexOutOfBoundsException");
        }
        try {
            plan.yAt(-1);
            throw new AssertionError("expected IndexOutOfBoundsException");
        } catch (IndexOutOfBoundsException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isEmpty(),
                    "ShapePlanView out-of-range yAt() throws descriptive IndexOutOfBoundsException");
        }
    }

    private static void expect(Class<? extends Throwable> expected, Runnable action) {
        try {
            action.run();
        } catch (Throwable thrown) {
            if (expected.isInstance(thrown)) {
                checks++;
                return;
            }
            throw new AssertionError("expected " + expected.getName() + " but got " + thrown, thrown);
        }
        throw new AssertionError("expected " + expected.getName());
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
