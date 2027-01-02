// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.core;

import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import io.github.jichuo1.meguviz.drawable.model.StateSpec;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Process-wide, bounded, LRU cache of compiled state tables.
 *
 * <p>Only the rule <em>conditions</em> matter to a compiled table, so the key is the ordered list
 * of {@link StateSpec}s and deliberately excludes colors: two lists with the same conditions but
 * different colors share one table.
 *
 * <p>Contract:
 * <ul>
 *   <li>Keys and values are immutable; no Drawable, Paint, Path, Rect or callback is retained.</li>
 *   <li>Fallback matchers (which only delegate to direct matching) are never cached.</li>
 *   <li>Table construction happens outside the lock; the lock only guards map operations.</li>
 *   <li>Lookup is expected once per drawable instance, never per query. A content-keyed
 *       {@code HashMap} in the query path is slower than direct matching for large rule lists.</li>
 *   <li>Access-order {@code LinkedHashMap.get} mutates the list, so lookups serialize on the
 *       monitor. This is acceptable at one lookup per instance; a per-frame caller would need a
 *       concurrent map plus a separate LRU list.</li>
 * </ul>
 */
public final class StateMatcherCache {
    /** Default cap: about 1024 small tables, or 8 worst-case K=16 tables. */
    public static final long DEFAULT_MAX_WEIGHT = 1L << 20;

    /** Distinct-ID counts above this need an explicit weight budget to be cached. */
    private static final int ALWAYS_CACHE_MAX_IDS = 8;

    /** Minimum fixed overhead for a compiled table (object shell + short[] array header). */
    private static final long MIN_TABLE_OVERHEAD_BYTES = 64L + 16L;

    private static final StateMatcherCache SHARED = new StateMatcherCache(DEFAULT_MAX_WEIGHT);

    private final long maxWeight;
    private final Key probeKey = new Key();
    private LinkedHashMap<Key, Entry> cache = new LinkedHashMap<Key, Entry>(16, 0.75f, true);
    private long weight;

    /** The process-wide cache used by {@code RecipeDrawable}. */
    public static StateMatcherCache shared() { return SHARED; }

    public StateMatcherCache(long maxWeight) {
        if (maxWeight < 1) throw new IllegalArgumentException("maxWeight must be positive");
        this.maxWeight = maxWeight;
    }

    /**
     * Returns a cached {@code short[]}-table {@link StateMatcher.PreparedMatcher} for
     * {@code rules}, or {@code null} when the rules exceed the table budget (more than 16 distinct
     * IDs, more than 32,767 rules, over the preparation budget, or exceeding the weight allowance).
     *
     * <p>Call once per drawable/owner initialization, never per frame or per query. Cache hits
     * allocate nothing by probing through a monitor-guarded reusable key. When this returns
     * {@code null}, keep using {@link StateMatcher#matchIndex} or hold a standalone
     * {@link StateMatcher#prepare(StateColorList)} instance (which uses the 64-bit bitmask
     * evaluator for up to 64 distinct IDs without entering this cache).</p>
     */
    public StateMatcher.PreparedMatcher acquire(StateColorList rules) {
        if (rules == null) throw new NullPointerException("rules");
        int count = rules.size();
        if (count > StateMatcher.MAX_TABLE_RULES) return null;

        synchronized (this) {
            probeKey.setProbe(rules);
            try {
                Entry hit = cache.get(probeKey);
                if (hit != null) return hit.matcher;
            } finally {
                probeKey.clearProbe();
            }
        }

        // Reject before building: a table that would be refused must not pay the preparation cost
        // (K=16/R=64 extrapolates to a few ms). Reuse the collected IDs directly when building.
        int[] idBuf = new int[StateMatcher.MAX_TABLE_IDS];
        int distinct = StateMatcher.collectDistinctIds(rules, idBuf, StateMatcher.MAX_TABLE_IDS);
        if (distinct > StateMatcher.MAX_TABLE_IDS) return null; // the matcher itself would not build a table
        if (((1L << distinct) * count) > StateMatcher.MAX_PREPARATION_OPERATIONS) return null;
        long payload = tableBytes(distinct);
        // Admission is decided by the table payload alone: the key and header bytes are bookkeeping,
        // and including them would reject the largest table (K=16 at default 1 MiB) by a few hundred bytes.
        if (distinct > ALWAYS_CACHE_MAX_IDS && payload > maxWeight / 8) return null;
        long keyBytes = Key.estimateRetainedBytes(rules);
        if (payload > maxWeight || keyBytes > maxWeight - payload
                || MIN_TABLE_OVERHEAD_BYTES > maxWeight - payload - keyBytes) {
            return null; // the entry could never stay resident
        }

        StateMatcher.PreparedMatcher built = StateMatcher.prepareTable(rules, idBuf, distinct);
        if (built.tableIdCount() < 0) return null;
        long overhead = built.tableOverheadBytes();
        if (overhead > maxWeight - payload - keyBytes) return null;
        long cost = payload + keyBytes + overhead;
        Key key = new Key(rules);

        synchronized (this) {
            Entry existing = cache.get(key);
            if (existing != null) return existing.matcher; // lost the race; keep the winner
            Iterator<Map.Entry<Key, Entry>> eldest = cache.entrySet().iterator();
            while (eldest.hasNext() && weight > maxWeight - cost) {
                Map.Entry<Key, Entry> entry = eldest.next();
                eldest.remove();
                weight -= entry.getValue().cost;
            }
            cache.put(key, new Entry(built, cost));
            weight += cost;
            return built;
        }
    }

    public synchronized long weight() { return weight; }

    public synchronized int size() { return cache.size(); }

    /**
     * Drops every cached table and rebuilds a compact bucket array; used by tests and by hosts that
     * release large resources.
     */
    public synchronized void clear() {
        cache = new LinkedHashMap<Key, Entry>(16, 0.75f, true);
        weight = 0;
    }

    /**
     * Evicts least-recently-used entries until the cached weight is at most {@code targetBytes}
     * ({@code 0} clears all entries and rebuilds a compact bucket array).
     *
     * @return total weight evicted
     * @throws IllegalArgumentException if {@code targetBytes < 0}
     */
    public synchronized long trimToWeight(long targetBytes) {
        if (targetBytes < 0) throw new IllegalArgumentException("targetBytes must be nonnegative");
        if (targetBytes == 0L) {
            long reclaimed = weight;
            if (!cache.isEmpty() || reclaimed != 0L) {
                cache = new LinkedHashMap<Key, Entry>(16, 0.75f, true);
                weight = 0L;
            }
            return reclaimed;
        }
        long reclaimed = 0L;
        Iterator<Map.Entry<Key, Entry>> eldest = cache.entrySet().iterator();
        while (eldest.hasNext() && weight > targetBytes) {
            Map.Entry<Key, Entry> entry = eldest.next();
            long entryCost = entry.getValue().cost;
            eldest.remove();
            weight -= entryCost;
            reclaimed += entryCost;
        }
        if (cache.isEmpty() && reclaimed > 0L) {
            cache = new LinkedHashMap<Key, Entry>(16, 0.75f, true);
            weight = 0L;
        }
        return reclaimed;
    }

    /**
     * Counts distinct condition IDs without building a table, stopping once the count exceeds the
     * largest table the matcher can compile. The scan is O(rules × ids) and lets the admission
     * check reject an oversized table before paying the preparation cost. Package-private for the
     * contract test, which pins the count itself (the admission outcome cannot reveal a dead scan).
     */
    static int distinctIds(StateColorList rules) {
        return StateMatcher.collectDistinctIds(rules, new int[StateMatcher.MAX_TABLE_IDS], StateMatcher.MAX_TABLE_IDS);
    }

    private static long tableBytes(int ids) {
        return 2L * (1L << ids);
    }

    private static final class Entry {
        final StateMatcher.PreparedMatcher matcher;
        final long cost;

        Entry(StateMatcher.PreparedMatcher matcher, long cost) {
            this.matcher = matcher;
            this.cost = cost;
        }
    }

    /**
     * Content key over the ordered rule conditions. The hash is computed once at construction (or
     * once per probe under the cache monitor) so lookup never re-walks every condition per bucket
     * comparison.
     */
    private static final class Key {
        private final StateSpec[] specs;
        private StateColorList probeRules;
        private int length;
        private int hash;

        /** Creates the monitor-guarded reusable probe key (never inserted into {@code cache}). */
        Key() {
            this.specs = null;
        }

        Key(StateColorList rules) {
            int count = rules.size();
            StateSpec[] copy = new StateSpec[count];
            int h = 1;
            for (int i = 0; i < count; i++) {
                StateSpec spec = rules.specAt(i);
                copy[i] = spec; // StateSpec is immutable, so sharing is safe
                h = 31 * h + spec.hashCode();
            }
            this.specs = copy;
            this.length = count;
            this.hash = h;
        }

        void setProbe(StateColorList rules) {
            int count = rules.size();
            int h = 1;
            for (int i = 0; i < count; i++) {
                h = 31 * h + rules.specAt(i).hashCode();
            }
            this.probeRules = rules;
            this.length = count;
            this.hash = h;
        }

        void clearProbe() {
            this.probeRules = null;
            this.length = 0;
            this.hash = 0;
        }

        private StateSpec specAt(int index) {
            return specs != null ? specs[index] : probeRules.specAt(index);
        }

        /**
         * Estimated retained bytes for the key shell, {@code StateSpec[]} array, and each
         * {@code StateSpec.conditions} {@code int[]} backing array (64-bit CompressedOops).
         */
        static long estimateRetainedBytes(StateColorList rules) {
            int count = rules.size();
            long bytes = 32L + 16L + 4L * count; // Key header + StateSpec[] header and refs
            for (int i = 0; i < count; i++) {
                bytes += 16L + 4L * rules.specAt(i).size(); // StateSpec.conditions int[]
            }
            return bytes;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Key)) return false;
            Key that = (Key) other;
            if (hash != that.hash || length != that.length) return false;
            for (int i = 0; i < length; i++) {
                if (!specAt(i).equals(that.specAt(i))) return false;
            }
            return true;
        }
    }
}
