// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.cache;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A bounded cache of expensive, pure results with single-flight production, meant to be shared by
 * many owners (for example every scene that needs the same background tile).
 *
 * <p><b>Lookup is never a computation.</b> {@link #peek} and the hit path of {@link #request} only
 * read memory without acquiring the write lock and allocate nothing, so a draw path can use them
 * on the owner thread; a miss is turned into work for the supplied {@link Executor} instead of being
 * done inline. {@link #computeNow} exists for the one case
 * that must be exact and synchronous (an export), and it deliberately never waits for the executor.</p>
 *
 * <p><b>One flight per key.</b> Concurrent requests for a missing key join the same flight: the
 * producer runs once, off any lock, and the result is cached and delivered to every subscriber that
 * is still interested. The first requester's producer runs, so equal keys must mean equal inputs.</p>
 *
 * <p><b>Subscribers are owner-confined and generation-checked.</b> A {@link Subscriber} is called on
 * the owner thread through the {@link OwnerPoster}, and only if it was not cancelled and still says
 * {@link Subscriber#isCurrent()} when the delivery runs; a result nobody wants any more is still
 * cached but not delivered. {@link Ticket#cancel} and every callback run on the owner thread, so a
 * cancelled subscriber is never called after {@code cancel} returned.</p>
 *
 * <p><b>Abandoned work does not pile up.</b> A flight that lost all its subscribers before it started
 * is dropped when its turn comes (and removed from a {@link ThreadPoolExecutor} queue at once), and
 * it is the first thing to give way when the flight limit is reached; a new request for the same key
 * revives it. A flight that already started finishes: its result is shared pure work and is cached,
 * unless {@link Builder#abandonRunning} asks the producer to stop at its next
 * {@link Cancellation} check.</p>
 *
 * <p><b>Bounds &amp; memory pressure.</b> Entries and total weight are capped (least recently used
 * goes first), and so is the number of live flights; past the flight limit {@link #request} answers
 * {@link Status#REJECTED_CAPACITY} without allocating instead of queuing without limit. In response
 * to {@code onTrimMemory}, call {@link #trimToWeight(long)} or {@link #clear()} instead of closing
 * and recreating the cache so in-flight work stays intact. The cache never recycles a value on
 * eviction, because the evicted value may still be on screen; use the {@link EvictionListener} to
 * release resources the owner knows are free. Drop references to terminal {@link Ticket} instances
 * once cancelled or delivered so they do not retain the shared cache via their owner link.</p>
 *
 * <p>Instances are thread-safe. Values must be immutable once produced.</p>
 */
public final class FlightCache<K, V> implements AutoCloseable {
    /** Computes the value for a key, on an executor thread. Must be pure and thread-safe. */
    public interface Producer<K, V> {
        /** Returns a non-null value; throwing fails every waiting subscriber and caches nothing. */
        V produce(K key, Cancellation cancellation) throws Exception;
    }

    /** Polled by long producers; true once the cache was closed or the work was abandoned (if enabled). */
    public interface Cancellation {
        boolean isCancelled();
    }

    /** Receives a result on the owner thread. */
    public interface Subscriber<V> {
        /** Checked on the owner thread just before delivery; false drops the delivery (stale generation). */
        boolean isCurrent();

        void onReady(V value);

        void onFailed(Throwable failure);
    }

    /** Runs a task on the owner thread (for example a main-looper post). May be called from any thread. */
    public interface OwnerPoster {
        /** False if the owner is gone; the delivery is then dropped. A thrown Throwable is treated the same way and counted. */
        boolean post(Runnable task);
    }

    /** Cost of one value against {@link Builder#maxWeight}, for example bytes. Must be stable. */
    public interface Weigher<V> {
        long weigh(V value);
    }

    public enum EvictionReason { CAPACITY, REPLACED, CLOSED }

    /** Called outside the cache lock, on the thread that caused the eviction. Throwables are counted, not thrown. */
    public interface EvictionListener<K, V> {
        void onEvicted(K key, V value, EvictionReason reason);
    }

    public enum Status {
        /** The value was cached; {@link Ticket#value} has it and no callback will follow. */
        READY,
        /** Another flight for the key is in progress; the subscriber was added to it. */
        JOINED,
        /** A new flight was queued. */
        STARTED,
        /** Too many flights; nothing was queued and no callback will follow. */
        REJECTED_CAPACITY,
        REJECTED_CLOSED
    }

    /** What {@link #request} returned. */
    public static final class Ticket<V> {
        private static final byte STATUS_READY = 0;
        private static final byte STATUS_JOINED = 1;
        private static final byte STATUS_STARTED = 2;
        private static final byte STATUS_REJECTED_CAPACITY = 3;
        private static final byte STATUS_REJECTED_CLOSED = 4;
        private static final Status[] STATUSES = {
            Status.READY, Status.JOINED, Status.STARTED,
            Status.REJECTED_CAPACITY, Status.REJECTED_CLOSED
        };

        // Four 1-byte fields pack into the 4-byte slot immediately after the 12-byte object header.
        private final byte statusCode;
        private volatile boolean cancelled;
        private boolean delivered;
        private boolean linked;

        // Six references (24 B) -> 40 B total on 64-bit CompressedOops (down from 64 B Ticket+Sub).
        // For STARTED/JOINED tickets, subscription points to this (a self-reference retains nothing
        // beyond the Ticket itself while preserving reflective retention contracts). subscriber,
        // flight, prevOrValue and next are all cleared to null at every terminal state.
        private final Ticket<V> subscription;
        private volatile FlightCache<?, V> owner;
        private Subscriber<V> subscriber;
        private Flight<?, V> flight;
        // Disjoint lifetimes: holds the cached V when statusCode == STATUS_READY; holds the
        // intrusive doubly-linked prev Ticket<V> while linked in a Flight for STARTED/JOINED.
        private Object prevOrValue;
        private Ticket<V> next;

        private Ticket(byte statusCode, V value) {
            this.statusCode = statusCode;
            this.prevOrValue = value;
            this.subscription = null;
            this.owner = null;
        }

        private Ticket(byte statusCode, Subscriber<V> subscriber, FlightCache<?, V> owner) {
            this.statusCode = statusCode;
            this.subscriber = subscriber;
            this.subscription = this;
            this.owner = owner;
        }

        public Status status() { return STATUSES[statusCode]; }

        /** The cached value for {@link Status#READY}, otherwise null. */
        @SuppressWarnings("unchecked")
        public V value() { return statusCode == STATUS_READY ? (V) prevOrValue : null; }

        /**
         * Withdraws the subscriber. Returns true if it will never be called; false if it already was
         * (or there was nothing to cancel). Owner thread only.
         */
        public boolean cancel() {
            if (subscription == null) return false;
            FlightCache<?, V> currentOwner = this.owner;
            if (currentOwner != null) return currentOwner.cancel(this);
            // owner is volatile: reading null observes any prior cancelled/delivered write.
            if (cancelled || delivered) return false;
            cancelled = true;
            return true;
        }

        @SuppressWarnings("unchecked")
        private Ticket<V> prevTicket() { return (Ticket<V>) prevOrValue; }

        private void setPrevTicket(Ticket<V> prev) { prevOrValue = prev; }
    }

    /** A consistent snapshot of the counters. */
    public static final class Stats {
        public final long hits, misses, joins, flightsStarted, produced, failures, evictions;
        public final long rejectedCapacity, abandonedDropped, cancelledSubscribers, delivered, droppedStale;
        public final long listenerFailures, version;
        public final int entries, flights;
        public final long weight;

        private Stats(long[] c, long version, int entries, long weight, int flights) {
            hits = c[0]; misses = c[1]; joins = c[2]; flightsStarted = c[3]; produced = c[4]; failures = c[5];
            evictions = c[6]; rejectedCapacity = c[7]; abandonedDropped = c[8]; cancelledSubscribers = c[9];
            delivered = c[10]; droppedStale = c[11]; listenerFailures = c[12];
            this.version = version;
            this.entries = entries;
            this.weight = weight;
            this.flights = flights;
        }

        @Override public String toString() {
            return "Stats{hits=" + hits + ", misses=" + misses + ", joins=" + joins + ", flightsStarted=" + flightsStarted
                    + ", produced=" + produced + ", failures=" + failures + ", evictions=" + evictions
                    + ", rejectedCapacity=" + rejectedCapacity + ", abandonedDropped=" + abandonedDropped
                    + ", cancelledSubscribers=" + cancelledSubscribers + ", delivered=" + delivered
                    + ", droppedStale=" + droppedStale + ", listenerFailures=" + listenerFailures
                    + ", version=" + version + ", entries=" + entries
                    + ", weight=" + weight + ", flights=" + flights + '}';
        }
    }

    public static <K, V> Builder<K, V> builder(Executor workers, OwnerPoster owner) {
        return new Builder<K, V>(workers, owner);
    }

    public static final class Builder<K, V> {
        private final Executor workers;
        private final OwnerPoster owner;
        private int maxEntries = 64;
        private long maxWeight = Long.MAX_VALUE;
        private boolean maxWeightSet;
        private int maxFlights = 16;
        private Weigher<V> weigher;
        private EvictionListener<K, V> listener;
        private boolean abandonRunning;

        private Builder(Executor workers, OwnerPoster owner) {
            this.workers = Objects.requireNonNull(workers, "workers");
            this.owner = Objects.requireNonNull(owner, "owner");
        }

        /** Default 64. */
        public Builder<K, V> maxEntries(int value) {
            if (value < 1) throw new IllegalArgumentException("maxEntries must be positive");
            maxEntries = value;
            return this;
        }

        /** Total weight cap; needs a {@link #weigher}. Default unbounded. */
        public Builder<K, V> maxWeight(long value) {
            if (value < 1) throw new IllegalArgumentException("maxWeight must be positive");
            maxWeight = value;
            maxWeightSet = true;
            return this;
        }

        /** Queued plus running flights allowed at once. Default 16. */
        public Builder<K, V> maxFlights(int value) {
            if (value < 1) throw new IllegalArgumentException("maxFlights must be positive");
            maxFlights = value;
            return this;
        }

        public Builder<K, V> weigher(Weigher<V> value) {
            weigher = Objects.requireNonNull(value, "weigher");
            return this;
        }

        public Builder<K, V> evictionListener(EvictionListener<K, V> value) {
            listener = Objects.requireNonNull(value, "listener");
            return this;
        }

        /** Let a running producer see {@link Cancellation#isCancelled()} once its last subscriber left. Default off. */
        public Builder<K, V> abandonRunning(boolean value) {
            abandonRunning = value;
            return this;
        }

        public FlightCache<K, V> build() {
            if (maxWeightSet && weigher == null) {
                throw new IllegalStateException("maxWeight requires a weigher");
            }
            return new FlightCache<K, V>(this);
        }
    }

    private enum FlightState { QUEUED, RUNNING, DONE }

    private static final class CacheEntry<K, V> {
        final K key;
        final V value;
        final long weight;
        final Ticket<V> readyTicket;
        volatile long lastAccess;
        volatile int pending;
        CacheEntry<K, V> pendingNext;
        // LRU doubly-linked list and residency flag, guarded by lock.
        CacheEntry<K, V> prev;
        CacheEntry<K, V> next;
        boolean resident;

        CacheEntry(K key, V value, long weight, long accessSeq) {
            this.key = key;
            this.value = value;
            this.weight = weight;
            this.readyTicket = new Ticket<V>(Ticket.STATUS_READY, value);
            this.lastAccess = accessSeq;
            this.resident = true;
        }
    }

    @SuppressWarnings("rawtypes")
    private static final AtomicIntegerFieldUpdater<CacheEntry> PENDING_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(CacheEntry.class, "pending");

    private static final class Flight<K, V> implements Cancellation, Runnable {
        final K key;
        // Reference to owning cache for Cancellation.isCancelled() and Runnable.run(); cleared once terminal.
        volatile FlightCache<K, V> ownerCache;
        // Cleared under the lock once the flight reaches a terminal state, so a ticket that outlives
        // the flight cannot keep the producer (and whatever it captures) alive. Read under the lock
        // into a local before the producer runs, because close() may clear it while produce() runs.
        Producer<K, V> producer;
        // Intrusive doubly-linked Ticket subscriber list (FIFO order, O(1) cancel, single object per request).
        Ticket<V> subHead;
        Ticket<V> subTail;
        int subCount;
        FlightState state = FlightState.QUEUED;
        boolean detached;
        volatile boolean cancelled;
        volatile Runnable task;

        Flight(FlightCache<K, V> ownerCache, K key, Producer<K, V> producer) {
            this.ownerCache = ownerCache;
            this.key = key;
            this.producer = producer;
        }

        @Override public void run() {
            FlightCache<K, V> c = ownerCache;
            if (c != null) {
                c.run(this);
            } else {
                task = null;
            }
        }

        @Override public boolean isCancelled() {
            if (cancelled) return true;
            FlightCache<K, V> c = ownerCache;
            return c != null && c.closed;
        }

        void addSubscriber(Ticket<V> sub) {
            sub.flight = this;
            sub.linked = true;
            sub.setPrevTicket(subTail);
            sub.next = null;
            if (subTail == null) {
                subHead = sub;
            } else {
                subTail.next = sub;
            }
            subTail = sub;
            subCount++;
        }

        boolean removeSubscriber(Ticket<V> sub) {
            if (!sub.linked) return false;
            sub.linked = false;
            Ticket<V> p = sub.prevTicket();
            Ticket<V> n = sub.next;
            if (p != null) p.next = n;
            else subHead = n;
            if (n != null) n.setPrevTicket(p);
            else subTail = p;
            sub.prevOrValue = null;
            sub.next = null;
            subCount--;
            return true;
        }
    }

    private static final Cancellation NEVER = new Cancellation() {
        @Override public boolean isCancelled() { return false; }
    };

    private static final Ticket<Object> REJECTED_CAPACITY_TICKET =
            new Ticket<Object>(Ticket.STATUS_REJECTED_CAPACITY, null);
    private static final Ticket<Object> REJECTED_CLOSED_TICKET =
            new Ticket<Object>(Ticket.STATUS_REJECTED_CLOSED, null);

    private static final int HIT_STRIPES = 8;
    private static final int HIT_STRIDE = 8;

    private static final int HITS = 0, MISSES = 1, JOINS = 2, STARTED = 3, PRODUCED = 4, FAILURES = 5, EVICTIONS = 6,
            REJECTED = 7, ABANDONED = 8, CANCELLED = 9, DELIVERED = 10, STALE = 11, LISTENER_FAILURES = 12, COUNTERS = 13;

    private final Object lock = new Object();
    private final Executor workers;
    private final OwnerPoster owner;
    private final int maxEntries;
    private final long maxWeight;
    private final boolean maxWeightBounded;
    private final int maxFlights;
    private final Weigher<V> weigher;
    private final EvictionListener<K, V> listener;
    private final boolean abandonRunning;

    // Lock-free read map (only API 1 get/put/remove/clear are used for Android minSdk 21 safety).
    private final ConcurrentHashMap<K, CacheEntry<K, V>> map = new ConcurrentHashMap<K, CacheEntry<K, V>>();
    // Intrusive LRU list guarded by lock; lruTail is volatile for lock-free MRU fast-path skip.
    private CacheEntry<K, V> lruHead;
    private volatile CacheEntry<K, V> lruTail;
    private int entryCount;
    // Lock-free pending LRU touch stack + monotonic access sequence (API 1 Atomic primitives).
    private final AtomicReference<CacheEntry<K, V>> pendingHead = new AtomicReference<CacheEntry<K, V>>();
    private final AtomicLong accessClock = new AtomicLong();
    private static final int INITIAL_DRAIN_CAP = 16;
    private static final int SHRINK_HYSTERESIS = 8;
    // Reusable scratch arrays under lock for sorting drained touches by accessClock (zero steady-state alloc).
    @SuppressWarnings("unchecked")
    private CacheEntry<K, V>[] drainScratch = (CacheEntry<K, V>[]) new CacheEntry<?, ?>[INITIAL_DRAIN_CAP];
    private long[] drainAccess = new long[INITIAL_DRAIN_CAP];
    private int drainShrinkStreak;

    // Active flights map (field name preserved for reflective contract tests).
    private final Map<K, Flight<K, V>> flights = new LinkedHashMap<K, Flight<K, V>>();
    // Count of QUEUED flights in {@code flights} that currently have subCount == 0 (guarded by lock).
    private int abandonedQueued;
    // Count of cancelled RUNNING flights replaced in {@code flights} that are still executing (guarded by lock).
    private int detachedRunning;

    // Counters written only under lock (hits uses striped AtomicLongArray for lock-free read scaling).
    private final long[] counts = new long[COUNTERS];
    private final AtomicLongArray hitStripes = new AtomicLongArray(HIT_STRIPES * HIT_STRIDE);
    // Written outside the lock (delivery on the owner thread, eviction listeners on any thread).
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong stale = new AtomicLong();
    private final AtomicLong listenerFailures = new AtomicLong();
    private long weight;
    private volatile long version;
    private volatile boolean closed;

    private FlightCache(Builder<K, V> builder) {
        workers = builder.workers;
        owner = builder.owner;
        maxEntries = builder.maxEntries;
        maxWeight = builder.maxWeight;
        maxWeightBounded = builder.maxWeightSet;
        maxFlights = builder.maxFlights;
        weigher = builder.weigher;
        listener = builder.listener;
        abandonRunning = builder.abandonRunning;
    }

    @SuppressWarnings("unchecked")
    private static <V> Ticket<V> rejectedCapacityTicket() {
        return (Ticket<V>) REJECTED_CAPACITY_TICKET;
    }

    @SuppressWarnings("unchecked")
    private static <V> Ticket<V> rejectedClosedTicket() {
        return (Ticket<V>) REJECTED_CLOSED_TICKET;
    }

    /**
     * Lock-free, zero-allocation memory lookup returning the cached value or {@code null}. Safe on
     * the UI/draw thread; never computes and never blocks on a producer.
     */
    public V peek(K key) {
        Objects.requireNonNull(key, "key");
        if (closed) return null;
        CacheEntry<K, V> hit = map.get(key);
        if (hit == null) return null;
        recordHit(hit);
        return hit.value;
    }

    /**
     * Returns the cached value, joins the in-flight production for {@code key}, or starts a new
     * flight.
     *
     * <p><b>Important hit contract:</b> when the cache already holds {@code key}, this method takes
     * a lock-free, zero-allocation fast path returning a {@link Status#READY} ticket and
     * <b>never invokes {@link Subscriber#onReady}</b>. Callers must inspect
     * {@code ticket.status() == Status.READY} immediately and consume {@link Ticket#value()}
     * synchronously. {@link Status#REJECTED_CAPACITY} and {@link Status#REJECTED_CLOSED} likewise
     * allocate nothing and trigger no callbacks.</p>
     *
     * <p>For {@link Status#STARTED} and {@link Status#JOINED}, exactly one of the subscriber's
     * callbacks follows on the owner thread unless it is cancelled, stale, or the cache is closed.
     * If the executor refuses the task with a {@link RejectedExecutionException}, the flight is
     * rolled back and {@link Status#REJECTED_CAPACITY} is returned. Any other
     * {@link RuntimeException} (or an {@link Error}) from the executor rolls the flight back,
     * delivers the failure to the subscribers that joined in the meantime, and is then rethrown
     * to the caller.</p>
     */
    public Ticket<V> request(K key, Producer<K, V> producer, Subscriber<V> subscriber) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(subscriber, "subscriber");
        if (closed) {
            return rejectedClosedTicket();
        }
        // Lock-free, zero-allocation cache hit fast path.
        CacheEntry<K, V> fastHit = map.get(key);
        if (fastHit != null) {
            recordHit(fastHit);
            return fastHit.readyTicket;
        }

        Runnable unqueueTask = null;
        Flight<K, V> start = null;
        Ticket<V> ticket = null;
        synchronized (lock) {
            if (closed) {
                return rejectedClosedTicket();
            }
            CacheEntry<K, V> hit = map.get(key);
            if (hit != null) {
                recordHit(hit);
                return hit.readyTicket;
            }
            counts[MISSES]++;
            Flight<K, V> joined = flights.get(key);
            if (joined != null && !joined.cancelled) {
                if (joined.state == FlightState.QUEUED && joined.subCount == 0) {
                    abandonedQueued--;
                }
                ticket = new Ticket<V>(Ticket.STATUS_JOINED, subscriber, this);
                joined.addSubscriber(ticket);
                counts[JOINS]++;
            } else {
                // A flight told to stop (every subscriber left, abandonRunning) is replaced rather than joined;
                // it ends on its own, continues counting toward maxFlights until done, and only removes
                // the map entry if the entry is still itself.
                int liveFlights = flights.size() + detachedRunning;
                boolean rejected = false;
                Flight<K, V> dropped = null;
                if (liveFlights >= maxFlights) {
                    dropped = dropOneAbandoned();
                    rejected = dropped == null;
                }
                if (rejected) {
                    counts[REJECTED]++;
                    ticket = rejectedCapacityTicket();
                } else {
                    if (dropped != null) {
                        unqueueTask = dropped.task;
                    }
                    if (joined != null && joined.state == FlightState.RUNNING && !joined.detached) {
                        joined.detached = true;
                        detachedRunning++;
                    }
                    ticket = new Ticket<V>(Ticket.STATUS_STARTED, subscriber, this);
                    Flight<K, V> newFlight = new Flight<K, V>(this, key, producer);
                    newFlight.addSubscriber(ticket);
                    // Flight implements Runnable directly (eliminating a per-start wrapper), and
                    // task is assigned under the lock so concurrent close()/computeNow()/dropOneAbandoned()
                    // always observe it for ThreadPoolExecutor queue removal.
                    newFlight.task = newFlight;
                    start = newFlight;
                    flights.put(key, newFlight);
                    counts[STARTED]++;
                }
            }
        }
        if (unqueueTask != null) removeOneFromQueue(unqueueTask);
        if (start == null) return ticket;
        final Flight<K, V> flight = start;
        try {
            workers.execute(flight);
        } catch (Throwable thrown) {
            // A custom executor may fail for a reason that is not a capacity refusal (an
            // IllegalStateException, a NullPointerException, ...). The host cannot treat that as a
            // rejection, so the flight is rolled back exactly like a refusal and the original
            // exception is rethrown: a flight left behind would never run, and every later request
            // for the key would join it and never be called back. Errors are rolled back and
            // rethrown for the same reason.
            Ticket<V> others = null;
            synchronized (lock) {
                // An executor may run the task synchronously (or start it asynchronously) and only
                // then throw; only roll back if this flight is still queued and owned by us.
                boolean ownsQueuedFlight = flights.get(key) == flight && flight.state == FlightState.QUEUED;
                if (ownsQueuedFlight) {
                    if (flight.subCount == 0) {
                        abandonedQueued--;
                    }
                    flights.remove(key);
                    flight.state = FlightState.DONE;
                    flight.producer = null;
                    flight.task = null;
                    flight.ownerCache = null;
                    counts[STARTED]--;
                    counts[REJECTED]++;
                    flight.removeSubscriber(ticket);
                    ticket.cancelled = true;
                    ticket.subscriber = null;
                    ticket.flight = null;
                    ticket.prevOrValue = null;
                    ticket.next = null;
                    ticket.owner = null;
                    others = drain(flight);
                }
            }
            // Requests that joined in the meantime were promised a callback; they get the failure.
            if (others != null) deliverAll(others, null, thrown);
            if (thrown instanceof Error) throw (Error) thrown;
            if (thrown instanceof RejectedExecutionException) {
                return rejectedCapacityTicket();
            }
            throw (RuntimeException) thrown;
        }
        // If close() raced between releasing the lock and workers.execute(), remove from pool queue.
        if (closed) {
            removeOneFromQueue(flight);
        }
        return ticket;
    }

    /**
     * Produces the value on the calling thread and returns it, or returns the cached one. It never
     * waits for the executor, so it cannot deadlock behind queued work; the price is that a flight
     * already running for the key may produce the same value again. A flight still queued for the key
     * is completed with this value instead of running.
     *
     * The produced value is normally cached, but a value heavier than the configured
     * {@link Builder#maxWeight} is returned to the caller without being cached (and without an
     * eviction notification). Callers must not assume {@code peek(key)} is non-null afterwards.
     */
    public V computeNow(K key, Producer<K, V> producer) throws Exception {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(producer, "producer");
        if (closed) throw new IllegalStateException("cache closed");
        CacheEntry<K, V> fastHit = map.get(key);
        if (fastHit != null) {
            recordHit(fastHit);
            return fastHit.value;
        }
        V value = Objects.requireNonNull(producer.produce(key, NEVER), "producer returned null");
        long cost = cost(value);
        List<Eviction<K, V>> evicted = null;
        Runnable unqueueTask = null;
        Ticket<V> waiting = null;
        V result = value;
        synchronized (lock) {
            if (closed) throw new IllegalStateException("cache closed");
            CacheEntry<K, V> existing = map.get(key);
            if (existing != null) {
                recordHit(existing);
                result = existing.value;
            } else {
                evicted = publish(key, value, cost);
                Flight<K, V> queued = flights.get(key);
                if (queued != null && queued.state == FlightState.QUEUED) {
                    if (queued.subCount == 0) {
                        abandonedQueued--;
                    }
                    flights.remove(key);
                    queued.state = FlightState.DONE;
                    unqueueTask = queued.task;
                    queued.producer = null;
                    queued.ownerCache = null;
                    waiting = drain(queued);
                }
            }
        }
        if (unqueueTask != null) removeOneFromQueue(unqueueTask);
        notifyEvicted(evicted);
        if (waiting != null) deliverAll(waiting, result, null);
        return result;
    }

    /**
     * Evicts all cached entries with {@link EvictionReason#CAPACITY} without closing the cache or
     * cancelling in-flight work. Safe to call in response to memory pressure.
     */
    public void clear() {
        trimToWeight(0L);
    }

    /**
     * Evicts least-recently-used cached entries until the total cached weight is at most
     * {@code maxWeight} (0 clears all cached entries, including zero-weight entries), notifying the
     * eviction listener outside the lock with {@link EvictionReason#CAPACITY}. Does not close the
     * cache or cancel in-flight work.
     *
     * @return total weight evicted
     */
    public long trimToWeight(long maxWeight) {
        if (maxWeight < 0) throw new IllegalArgumentException("maxWeight must be nonnegative");
        List<Eviction<K, V>> evicted = null;
        long reclaimed = 0L;
        synchronized (lock) {
            if (closed) return 0L;
            if (lruHead == null) {
                if (maxWeight == 0L) resetDrainBuffers();
                return 0L;
            }
            try {
                drainPendingTouches();
                while (lruHead != null && (maxWeight == 0L || weight > maxWeight)) {
                    CacheEntry<K, V> victim = lruHead;
                    unlinkLru(victim);
                    victim.resident = false;
                    map.remove(victim.key, victim);
                    entryCount--;
                    weight -= victim.weight;
                    reclaimed += victim.weight;
                    counts[EVICTIONS]++;
                    if (listener != null) {
                        if (evicted == null) evicted = new ArrayList<Eviction<K, V>>();
                        evicted.add(new Eviction<K, V>(victim.key, victim.value, EvictionReason.CAPACITY));
                    }
                }
            } finally {
                if (maxWeight == 0L) resetDrainBuffers();
            }
        }
        notifyEvicted(evicted);
        return reclaimed;
    }

    /**
     * Increments once for each value that actually enters the cache, so a host can tell that new
     * content became available. A value heavier than the whole budget, or one superseded by a
     * concurrent publish of the same key, is delivered to callers but never cached and never bumps
     * this counter. Hosts that need to observe *every* delivery (including oversize ones) must use
     * {@link Subscriber#onReady} rather than polling this value.
     */
    public long version() {
        return version;
    }

    public Stats stats() {
        synchronized (lock) {
            long[] values = new long[COUNTERS];
            System.arraycopy(counts, 0, values, 0, COUNTERS);
            values[HITS] = sumHits();
            values[DELIVERED] = delivered.get();
            values[STALE] = stale.get();
            values[LISTENER_FAILURES] = listenerFailures.get();
            return new Stats(values, version, entryCount, weight, flights.size() + detachedRunning);
        }
    }

    public boolean isClosed() { return closed; }

    /** Drops everything: no subscriber is called again, queued work never runs, running producers see cancellation. */
    @Override public void close() {
        List<Eviction<K, V>> evicted = null;
        List<Runnable> unqueue = null;
        synchronized (lock) {
            if (closed) return;
            closed = true;
            map.clear();
            CacheEntry<K, V> cursor = lruHead;
            if (listener != null && entryCount > 0) {
                evicted = new ArrayList<Eviction<K, V>>(entryCount);
            }
            while (cursor != null) {
                CacheEntry<K, V> next = cursor.next;
                cursor.prev = null;
                cursor.next = null;
                cursor.resident = false;
                if (evicted != null) {
                    evicted.add(new Eviction<K, V>(cursor.key, cursor.value, EvictionReason.CLOSED));
                }
                cursor = next;
            }
            lruHead = null;
            lruTail = null;
            entryCount = 0;
            weight = 0;
            clearPendingStack();
            resetDrainBuffers();
            for (Flight<K, V> flight : flights.values()) {
                flight.cancelled = true;
                // Collect the task so a queued task can still be removed from a ThreadPoolExecutor
                // queue below. The field itself is left alone: clearing it here could race with
                // request()'s execute call.
                if (flight.state == FlightState.QUEUED && flight.task != null) {
                    if (unqueue == null) unqueue = new ArrayList<Runnable>();
                    unqueue.add(flight.task);
                }
                flight.producer = null;
                Ticket<V> sub = flight.subHead;
                while (sub != null) {
                    Ticket<V> nextSub = sub.next;
                    sub.cancelled = true;
                    // close() is terminal for every subscriber, including ones a caller still holds
                    // a Ticket for; break the Ticket -> Cache/Flight/Subscriber/neighbor chain.
                    sub.subscriber = null;
                    sub.flight = null;
                    sub.prevOrValue = null;
                    sub.next = null;
                    sub.linked = false;
                    sub.owner = null;
                    sub = nextSub;
                }
                flight.subHead = null;
                flight.subTail = null;
                flight.subCount = 0;
            }
            flights.clear();
            abandonedQueued = 0;
        }
        // Drop any touch pushed concurrently right as closed became true.
        clearPendingStack();
        removeFromQueue(unqueue);
        notifyEvicted(evicted);
    }

    private void run(Flight<K, V> flight) {
        Producer<K, V> producer;
        synchronized (lock) {
            if (flight.state != FlightState.QUEUED) {
                // Superseded (computeNow) or re-entered: nothing is going to consume it.
                flight.producer = null;
                flight.task = null;
                flight.ownerCache = null;
                return;
            }
            if (closed || flight.subCount == 0) {
                if (flight.subCount == 0 && flights.get(flight.key) == flight) {
                    abandonedQueued--;
                }
                if (flights.get(flight.key) == flight) flights.remove(flight.key);
                flight.state = FlightState.DONE;
                flight.producer = null;
                flight.task = null;
                flight.ownerCache = null;
                if (!closed) counts[ABANDONED]++;
                return;
            }
            flight.state = FlightState.RUNNING;
            // Read under the lock: close() may clear producer while produce() runs, but this local
            // keeps the producer alive for the duration and the produce call itself is unsynchronized.
            producer = flight.producer;
        }
        V value = null;
        long cost = 0;
        Throwable failure = null;
        try {
            value = Objects.requireNonNull(producer.produce(flight.key, flight), "producer returned null");
            cost = cost(value);
        } catch (Throwable thrown) {
            failure = thrown;
        }
        List<Eviction<K, V>> evicted = null;
        Ticket<V> targets;
        synchronized (lock) {
            flight.state = FlightState.DONE;
            flight.producer = null;
            flight.task = null;
            flight.ownerCache = null;
            if (flight.detached) {
                flight.detached = false;
                detachedRunning--;
            }
            if (flights.get(flight.key) == flight) flights.remove(flight.key);
            if (failure != null) {
                counts[FAILURES]++;
            } else if (!closed) {
                // A running flight may have been overtaken by computeNow for the same key.
                // Deliver the value that actually became cached, so every subscriber observes
                // the same reference and no REPLACED eviction is emitted for a superseded result.
                CacheEntry<K, V> existing = map.get(flight.key);
                if (existing != null) {
                    value = existing.value;
                } else {
                    evicted = publish(flight.key, value, cost);
                }
            }
            targets = drain(flight);
        }
        if (isFatal(failure)) {
            releaseAll(targets);
            throw (Error) failure;
        }
        notifyEvicted(evicted);
        if (targets != null) deliverAll(targets, value, failure);
        if (failure instanceof Error) throw (Error) failure;
    }

    /**
     * Caller holds the lock and verified {@code key} is not currently cached. Publishes
     * {@code value} if it fits within {@link #maxWeight}, pre-evicting LRU entries using
     * overflow-safe subtraction before insertion.
     *
     * Two rules keep the cache's observable state honest:
     * (1) A value heavier than the whole budget is delivered to its callers but never cached.
     * (2) Publishing a key that is already cached is idempotent (checked by caller / here).
     */
    private List<Eviction<K, V>> publish(K key, V value, long cost) {
        if (maxWeightBounded && cost > maxWeight) return null;
        if (pendingHead.get() != null) {
            drainPendingTouches();
        }
        List<Eviction<K, V>> evicted = null;
        // Pre-evict before inserting so total weight never overflows signed long (even when only
        // a weigher is configured with default maxWeight == Long.MAX_VALUE) and map stays bounded.
        while (lruHead != null && (entryCount >= maxEntries || weight > maxWeight - cost)) {
            CacheEntry<K, V> victim = lruHead;
            unlinkLru(victim);
            victim.resident = false;
            map.remove(victim.key, victim);
            entryCount--;
            weight -= victim.weight;
            counts[EVICTIONS]++;
            if (listener != null) {
                if (evicted == null) evicted = new ArrayList<Eviction<K, V>>();
                evicted.add(new Eviction<K, V>(victim.key, victim.value, EvictionReason.CAPACITY));
            }
        }
        long seq = accessClock.incrementAndGet();
        CacheEntry<K, V> entry = new CacheEntry<K, V>(key, value, cost, seq);
        appendTail(entry);
        entryCount++;
        weight += cost;
        version++;
        counts[PRODUCED]++;
        map.put(key, entry);
        return evicted;
    }

    private void recordHit(CacheEntry<K, V> entry) {
        long tid = Thread.currentThread().getId();
        int mixed = (int) (tid ^ (tid >>> 32)) * 0x9E3779B9;
        int stripe = (mixed >>> 29) * HIT_STRIDE;
        hitStripes.getAndIncrement(stripe);
        // Fast skip: if entry is already MRU and no other touches are pending, LRU order is unchanged.
        if (entry == lruTail && pendingHead.get() == null) {
            return;
        }
        // Strict Dekker protocol with drainPendingTouches():
        // Reader writes volatile lastAccess THEN reads volatile pending;
        // Drainer clears pendingNext, writes volatile pending = 0, THEN reads volatile lastAccess.
        // Thus either drainer sees the new timestamp or reader sees pending == 0 and re-enqueues.
        long seq = accessClock.incrementAndGet();
        entry.lastAccess = seq;
        if (entry.pending == 0 && PENDING_UPDATER.compareAndSet(entry, 0, 1)) {
            CacheEntry<K, V> head;
            do {
                head = pendingHead.get();
                entry.pendingNext = head;
            } while (!pendingHead.compareAndSet(head, entry));
            if (closed) {
                clearPendingStack();
            }
        }
    }

    private long sumHits() {
        long total = 0L;
        for (int i = 0; i < HIT_STRIPES; i++) {
            total += hitStripes.get(i * HIT_STRIDE);
        }
        return total;
    }

    /** Caller holds lock. Drains pending lock-free LRU touches and replays them in accessClock order. */
    @SuppressWarnings("unchecked")
    private void drainPendingTouches() {
        CacheEntry<K, V> stack = pendingHead.getAndSet(null);
        if (stack == null) return;
        // Fast single-node path: zero array touch.
        CacheEntry<K, V> firstNext = stack.pendingNext;
        if (firstNext == null) {
            stack.pending = 0;
            if (stack.resident) {
                moveToTail(stack);
            }
            if (drainScratch.length > INITIAL_DRAIN_CAP) {
                maybeShrinkDrain(1);
            }
            return;
        }
        CacheEntry<K, V>[] scratch = drainScratch;
        long[] access = drainAccess;
        int n = 0;
        CacheEntry<K, V> remaining = stack;
        try {
            while (remaining != null) {
                CacheEntry<K, V> node = remaining;
                remaining = node.pendingNext;
                node.pendingNext = null;
                // Dekker partner to recordHit(): write pending = 0 BEFORE reading lastAccess.
                node.pending = 0;
                long ts = node.lastAccess;
                if (node.resident) {
                    if (n == scratch.length) {
                        int newCap = scratch.length << 1;
                        CacheEntry<K, V>[] grown = (CacheEntry<K, V>[]) new CacheEntry<?, ?>[newCap];
                        long[] grownAccess = new long[newCap];
                        System.arraycopy(scratch, 0, grown, 0, n);
                        System.arraycopy(access, 0, grownAccess, 0, n);
                        scratch = grown;
                        access = grownAccess;
                        drainScratch = grown;
                        drainAccess = grownAccess;
                        drainShrinkStreak = 0;
                    }
                    scratch[n] = node;
                    access[n] = ts;
                    n++;
                }
            }
        } catch (Throwable failure) {
            for (int i = 0; i < n; i++) {
                scratch[i] = null;
            }
            while (remaining != null) {
                CacheEntry<K, V> rest = remaining;
                remaining = rest.pendingNext;
                rest.pendingNext = null;
                rest.pending = 0;
            }
            if (failure instanceof Error) throw (Error) failure;
            throw (RuntimeException) failure;
        }
        if (n == 0) {
            if (drainScratch.length > INITIAL_DRAIN_CAP) {
                maybeShrinkDrain(0);
            }
            return;
        }
        if (n == 1) {
            moveToTail(scratch[0]);
            scratch[0] = null;
            if (drainScratch.length > INITIAL_DRAIN_CAP) {
                maybeShrinkDrain(1);
            }
            return;
        }
        // Sort touched entries by ascending snapshot timestamp so the most recently accessed becomes lruTail.
        sortByAccess(scratch, access, n);
        for (int i = 0; i < n; i++) {
            CacheEntry<K, V> entry = scratch[i];
            scratch[i] = null;
            moveToTail(entry);
        }
        if (drainScratch.length > INITIAL_DRAIN_CAP) {
            maybeShrinkDrain(n);
        }
    }

    /** Caller holds lock. Shrinks drain buffers by half after sustained low utilization. */
    @SuppressWarnings("unchecked")
    private void maybeShrinkDrain(int drained) {
        if (drained <= (drainScratch.length >>> 2)) {
            if (++drainShrinkStreak >= SHRINK_HYSTERESIS) {
                int newCap = Math.max(INITIAL_DRAIN_CAP, drainScratch.length >>> 1);
                drainScratch = (CacheEntry<K, V>[]) new CacheEntry<?, ?>[newCap];
                drainAccess = new long[newCap];
                drainShrinkStreak = 0;
            }
        } else {
            drainShrinkStreak = 0;
        }
    }

    /** Caller holds lock. Restores drain buffers to initial capacity. */
    @SuppressWarnings("unchecked")
    private void resetDrainBuffers() {
        if (drainScratch.length > INITIAL_DRAIN_CAP) {
            drainScratch = (CacheEntry<K, V>[]) new CacheEntry<?, ?>[INITIAL_DRAIN_CAP];
            drainAccess = new long[INITIAL_DRAIN_CAP];
        }
        drainShrinkStreak = 0;
    }

    private static <K, V> void sortByAccess(CacheEntry<K, V>[] a, long[] ts, int n) {
        if (n <= 24) {
            for (int i = 1; i < n; i++) {
                CacheEntry<K, V> key = a[i];
                long keyAccess = ts[i];
                int j = i - 1;
                while (j >= 0 && ts[j] > keyAccess) {
                    a[j + 1] = a[j];
                    ts[j + 1] = ts[j];
                    j--;
                }
                a[j + 1] = key;
                ts[j + 1] = keyAccess;
            }
            return;
        }
        // Heap sort for larger batches: O(n log n) worst-case, zero allocation, in-place.
        for (int i = (n >>> 1) - 1; i >= 0; i--) {
            siftDown(a, ts, i, n);
        }
        for (int end = n - 1; end > 0; end--) {
            CacheEntry<K, V> tmp = a[0];
            long tmpTs = ts[0];
            a[0] = a[end];
            ts[0] = ts[end];
            a[end] = tmp;
            ts[end] = tmpTs;
            siftDown(a, ts, 0, end);
        }
    }

    private static <K, V> void siftDown(CacheEntry<K, V>[] a, long[] ts, int i, int n) {
        CacheEntry<K, V> item = a[i];
        long itemAccess = ts[i];
        int half = n >>> 1;
        while (i < half) {
            int child = (i << 1) + 1;
            int right = child + 1;
            if (right < n && ts[right] > ts[child]) {
                child = right;
            }
            if (itemAccess >= ts[child]) break;
            a[i] = a[child];
            ts[i] = ts[child];
            i = child;
        }
        a[i] = item;
        ts[i] = itemAccess;
    }

    private void clearPendingStack() {
        CacheEntry<K, V> node = pendingHead.getAndSet(null);
        while (node != null) {
            CacheEntry<K, V> next = node.pendingNext;
            node.pendingNext = null;
            node.pending = 0;
            node = next;
        }
    }

    /** Caller holds lock. */
    private void appendTail(CacheEntry<K, V> entry) {
        CacheEntry<K, V> tail = lruTail;
        entry.prev = tail;
        entry.next = null;
        if (tail == null) {
            lruHead = entry;
        } else {
            tail.next = entry;
        }
        lruTail = entry;
    }

    /** Caller holds lock. */
    private void unlinkLru(CacheEntry<K, V> entry) {
        CacheEntry<K, V> p = entry.prev;
        CacheEntry<K, V> n = entry.next;
        if (p != null) p.next = n;
        else lruHead = n;
        if (n != null) n.prev = p;
        else lruTail = p;
        entry.prev = null;
        entry.next = null;
    }

    /** Caller holds lock. */
    private void moveToTail(CacheEntry<K, V> entry) {
        if (entry == lruTail) return;
        unlinkLru(entry);
        appendTail(entry);
    }

    /**
     * Caller holds the lock. Removes the oldest queued flight that nobody waits for and returns it so
     * the caller can take its task out of a thread pool queue, or null when there is none.
     */
    private Flight<K, V> dropOneAbandoned() {
        if (abandonedQueued == 0) return null;
        for (Iterator<Flight<K, V>> it = flights.values().iterator(); it.hasNext(); ) {
            Flight<K, V> flight = it.next();
            if (flight.state == FlightState.QUEUED && flight.subCount == 0) {
                it.remove();
                abandonedQueued--;
                flight.state = FlightState.DONE;
                flight.producer = null;
                flight.ownerCache = null;
                counts[ABANDONED]++;
                return flight;
            }
        }
        return null;
    }

    /** Caller holds the lock. Detaches the non-cancelled subscriber chain (O(1) head detach, zero list allocation). */
    private Ticket<V> drain(Flight<K, V> flight) {
        Ticket<V> head = flight.subHead;
        flight.subHead = null;
        flight.subTail = null;
        flight.subCount = 0;
        Ticket<V> outHead = null;
        Ticket<V> outTail = null;
        Ticket<V> cur = head;
        while (cur != null) {
            Ticket<V> next = cur.next;
            cur.prevOrValue = null;
            cur.next = null;
            cur.linked = false;
            if (!cur.cancelled) {
                if (outTail == null) {
                    outHead = cur;
                } else {
                    outTail.next = cur;
                }
                outTail = cur;
            }
            cur = next;
        }
        return outHead;
    }

    private boolean cancel(Ticket<V> sub) {
        synchronized (lock) {
            if (sub.cancelled || sub.delivered) return false;
            sub.cancelled = true;
            counts[CANCELLED]++;
            @SuppressWarnings("unchecked")
            Flight<K, V> flight = (Flight<K, V>) sub.flight;
            if (flight != null && flight.removeSubscriber(sub) && flight.subCount == 0) {
                if (flight.state == FlightState.QUEUED) {
                    abandonedQueued++;
                } else if (flight.state == FlightState.RUNNING && abandonRunning) {
                    flight.cancelled = true;
                }
            }
            // Cancelled means terminal: a retained Ticket must not keep the cache, callback, flight,
            // or neighboring tickets alive.
            sub.subscriber = null;
            sub.flight = null;
            sub.prevOrValue = null;
            sub.next = null;
            sub.owner = null;
            return true;
        }
    }

    private void deliverAll(Ticket<V> head, final V value, final Throwable failure) {
        Ticket<V> cur = head;
        while (cur != null) {
            final Ticket<V> sub = cur;
            cur = cur.next;
            sub.next = null;
            boolean accepted;
            try {
                accepted = owner.post(new Runnable() {
                    @Override public void run() { deliver(sub, value, failure); }
                });
            } catch (Throwable rejected) {
                if (isFatal(rejected)) {
                    release(sub);
                    releaseAll(cur);
                    throw (Error) rejected;
                }
                accepted = false;
            }
            if (!accepted) {
                stale.incrementAndGet();
                // Nobody will deliver this subscriber; drop its outbound references now.
                release(sub);
            }
        }
    }

    /** Clears a terminal subscriber's outbound references including owner. Caller may or may not hold the lock. */
    private void release(Ticket<V> sub) {
        synchronized (lock) {
            sub.subscriber = null;
            sub.flight = null;
            sub.prevOrValue = null;
            sub.next = null;
            sub.owner = null;
        }
    }

    /** Clears outbound references for a detached ticket chain without allocating. */
    private void releaseAll(Ticket<V> head) {
        if (head == null) return;
        synchronized (lock) {
            Ticket<V> cur = head;
            while (cur != null) {
                Ticket<V> next = cur.next;
                cur.subscriber = null;
                cur.flight = null;
                cur.prevOrValue = null;
                cur.next = null;
                cur.owner = null;
                cur = next;
            }
        }
    }

    private static boolean isFatal(Throwable error) {
        return error instanceof VirtualMachineError
                || error instanceof ThreadDeath
                || error instanceof LinkageError;
    }

    private void deliver(Ticket<V> sub, V value, Throwable failure) {
        Subscriber<V> target;
        synchronized (lock) {
            // closed is checked here as well as in close(): a delivery that was drained and posted
            // before close() is not in a flight any more, so close() cannot cancel it. Dropping it
            // keeps the documented "no subscriber is called after close" promise.
            if (sub.cancelled || closed) {
                stale.incrementAndGet();
                sub.cancelled = true;
                sub.subscriber = null;
                sub.flight = null;
                sub.prevOrValue = null;
                sub.next = null;
                sub.owner = null;
                return;
            }
            // Once delivered == true, cancel() immediately returns false and never reads subscriber
            // or flight again, so clearing outbound references here avoids a second lock in finally.
            sub.delivered = true;
            target = sub.subscriber;
            sub.subscriber = null;
            sub.flight = null;
            sub.prevOrValue = null;
            sub.next = null;
            sub.owner = null;
        }
        if (target == null || !target.isCurrent()) {
            stale.incrementAndGet();
            return;
        }
        delivered.incrementAndGet();
        if (failure == null) target.onReady(value);
        else target.onFailed(failure);
    }

    private long cost(V value) {
        if (weigher == null) return 1;
        long cost = weigher.weigh(value);
        if (cost < 0) throw new IllegalStateException("weigher returned a negative weight");
        return cost;
    }

    private void removeOneFromQueue(Runnable task) {
        if (task != null && workers instanceof ThreadPoolExecutor) {
            ((ThreadPoolExecutor) workers).remove(task);
        }
    }

    private void removeFromQueue(List<Runnable> tasks) {
        if (tasks == null || tasks.isEmpty() || !(workers instanceof ThreadPoolExecutor)) return;
        ThreadPoolExecutor pool = (ThreadPoolExecutor) workers;
        for (int i = 0; i < tasks.size(); i++) pool.remove(tasks.get(i));
    }

    private void notifyEvicted(List<Eviction<K, V>> evicted) {
        if (listener == null || evicted == null) return;
        for (int i = 0; i < evicted.size(); i++) {
            Eviction<K, V> eviction = evicted.get(i);
            try {
                listener.onEvicted(eviction.key, eviction.value, eviction.reason);
            } catch (Throwable failure) {
                if (isFatal(failure)) throw (Error) failure;
                listenerFailures.incrementAndGet();
            }
        }
    }

    private static final class Eviction<K, V> {
        final K key;
        final V value;
        final EvictionReason reason;
        Eviction(K key, V value, EvictionReason reason) {
            this.key = key;
            this.value = value;
            this.reason = reason;
        }
    }
}
