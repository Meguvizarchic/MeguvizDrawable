// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package io.github.jichuo1.meguviz.drawable.core;

import io.github.jichuo1.meguviz.drawable.model.StateSpec;
import io.github.jichuo1.meguviz.drawable.model.StateColorList;
import java.util.Arrays;

/**
 * Ordered state matching for {@link StateSpec} and {@link StateColorList} with no assumptions about
 * the number or magnitude of state IDs.
 *
 * <p>Use {@link #matches(StateSpec, int[])} and {@link #matchIndex(StateColorList, int[])} for
 * one-off direct checks. For repeated lookups against the same rule list, hold a compiled
 * {@link PreparedMatcher} from {@link #prepare(StateColorList)} (3-tier {@code O(state.length)}
 * dispatch: compact {@code short[]} lookup table, 64-bit bitmask evaluator for wide/over-budget
 * rule sets up to 64 distinct IDs, or direct fallback), or let {@code RecipeDrawable} acquire a
 * shared table lazily via {@link StateMatcherCache#shared()}.</p>
 */
public final class StateMatcher {
    /**
     * Distinct condition IDs at or below this count are compiled into a lookup table.
     * Larger ID sets fall back to direct/bitmask matching, so compilation never grows without bound.
     */
    static final int MAX_TABLE_IDS = 16;

    /**
     * Rule lists longer than this cannot use the compact table (a rule index would not fit
     * in a signed short) and fall back to direct/bitmask matching.
     */
    static final int MAX_TABLE_RULES = Short.MAX_VALUE;

    /**
     * Upper bound on the table-fill work, counted as {@code (1 << distinct IDs) * rules}.
     * Fills that would exceed this fall back to bitmask/direct matching, bounding only the table
     * build. The earlier ID scan is not bounded by this budget; its length depends on the
     * input rule list.
     */
    static final long MAX_PREPARATION_OPERATIONS = 1L << 22;

    /** Maximum distinct IDs supported by the 64-bit bitmask fallback evaluator. */
    private static final int MAX_BITMASK_IDS = 64;

    private static final int[] EMPTY_IDS = new int[0];

    /** Odd multiplicative hash constants tried when building a 1-probe perfect hash table. */
    private static final int[] HASH_MULTIPLIERS = {
            0x9E3779B9, 0x85EBCA6B, 0xC2B2AE35, 0x27D4EB2D,
            0x165667B1, 0x045D9F3B, 0x119DE1F3, 0x7FEB352D,
            0x846CA68B, 0x5BF03635, 0x61C88647, 0x9E3779B1
    };

    private StateMatcher() {}

    public static boolean matches(StateSpec spec, int[] state) {
        if (spec == null || state == null) {
            throw new NullPointerException("spec and state are required");
        }
        int stateLen = stateLength(state);
        return matchesBounded(spec, state, stateLen);
    }

    /** Returns the first matching rule index, or -1 when none matches. */
    public static int matchIndex(StateColorList rules, int[] state) {
        if (rules == null || state == null) {
            throw new NullPointerException("rules and state are required");
        }
        int stateLen = stateLength(state);
        int count = rules.size();
        for (int i = 0; i < count; i++) {
            if (matchesBounded(rules.specAt(i), state, stateLen)) {
                return i;
            }
        }
        return -1;
    }

    private static int stateLength(int[] state) {
        for (int i = 0; i < state.length; i++) {
            if (state[i] == 0) {
                return i;
            }
        }
        return state.length;
    }

    private static boolean matchesBounded(StateSpec spec, int[] state, int stateLen) {
        int specSize = spec.size();
        for (int i = 0; i < specSize; i++) {
            int condition = spec.conditionAt(i);
            if (condition == 0) {
                break;
            }
            int id = condition > 0 ? condition : -condition;
            boolean present = false;
            for (int j = 0; j < stateLen; j++) {
                if (state[j] == id) {
                    present = true;
                    break;
                }
            }
            if (present != (condition > 0)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Collects distinct positive condition IDs into {@code out} up to {@code limit}. Returns the
     * distinct count, or {@code limit + 1} immediately once an additional distinct ID is observed.
     */
    static int collectDistinctIds(StateColorList rules, int[] out, int limit) {
        int count = rules.size();
        int distinct = 0;
        for (int i = 0; i < count; i++) {
            StateSpec spec = rules.specAt(i);
            int specSize = spec.size();
            for (int j = 0; j < specSize; j++) {
                int condition = spec.conditionAt(j);
                if (condition == 0) {
                    break;
                }
                int id = condition > 0 ? condition : -condition;
                boolean seen = false;
                for (int k = 0; k < distinct; k++) {
                    if (out[k] == id) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    if (distinct == limit) {
                        return limit + 1;
                    }
                    out[distinct++] = id;
                }
            }
        }
        return distinct;
    }

    /**
     * Compiles an ordered rule list into a reusable matcher. The returned instance is not
     * cached; callers that match the same rules repeatedly should keep it and reuse it.
     * Rules referencing more than {@link #MAX_TABLE_IDS} distinct condition IDs, more than
     * {@link #MAX_TABLE_RULES} rules, or a table fill that would exceed
     * {@link #MAX_PREPARATION_OPERATIONS} checks use bitmask or direct matching.
     *
     * <p>The prepared result is pointwise identical to {@link #matchIndex}: same first-match
     * order, same positive/negative conditions, same zero terminators, same -1 when nothing
     * matches, and the same null checks. Unlike AOSP {@code StateListDrawable}, this library
     * does not perform a second wildcard pass; an empty rule is just an ordered rule.
     */
    public static PreparedMatcher prepare(StateColorList rules) {
        if (rules == null) {
            throw new NullPointerException("rules is required");
        }
        return new PreparedMatcher(rules);
    }

    /** Package-private entry for {@link StateMatcherCache}, reusing an already-collected ID array. */
    static PreparedMatcher prepareTable(StateColorList rules, int[] idBuffer, int distinct) {
        return new PreparedMatcher(rules, idBuffer, distinct);
    }

    /**
     * Reusable compiled form of one immutable rule list. A compact lookup table covers every
     * combination of the distinct condition IDs when there are at most
     * {@link #MAX_TABLE_IDS} of them; larger or over-budget rule sets use a 64-bit bitmask
     * evaluator when at most 64 distinct IDs appear, or delegate to direct matching otherwise.
     *
     * <p>Encoding a state runs in O(state length) via register-unrolled checks (K &lt;= 2) or a
     * compact multiplicative hash table (3 &lt;= K &lt;= 64), and table lookup is a single array
     * read. The table stores one signed short per combination, so its fixed payload upper bound is
     * 2 * 2^16 = 128 KiB (an {@code int} table would be 256 KiB).
     */
    public static final class PreparedMatcher {
        private static final int MODE_TABLE_CONST = 0;
        private static final int MODE_TABLE_1 = 1;
        private static final int MODE_TABLE_2 = 2;
        private static final int MODE_TABLE_PERFECT = 3;
        private static final int MODE_TABLE_PROBE = 4;
        private static final int MODE_BITMASK_CONST = 5;
        private static final int MODE_BITMASK_1 = 6;
        private static final int MODE_BITMASK_2 = 7;
        private static final int MODE_BITMASK_PERFECT = 8;
        private static final int MODE_BITMASK_PROBE = 9;
        private static final int MODE_DIRECT = 10;

        private final int mode;
        private final int id0;
        private final int id1;
        private final int hashMult;
        private final int hashShift;
        private final int[] hashKeys;
        /** Unsigned 16-bit bitmask (1 << bit) per hash slot for table mode. */
        private final char[] hashMasks;
        /** Bit position [0..63] per hash slot for 64-bit bitmask mode. */
        private final byte[] hashBitPos;
        private final int distinctCount;
        // Preserved field name: reflectively inspected by StateMatcherFastPathTest.tableBuilt().
        private final short[] table;
        // 64-bit bitmask fallback fields (non-null only when table == null and distinct <= 64).
        private final long[] longRelevant;
        private final long[] longExpected;
        private final int[] longRuleIndices;
        private final int constResult;
        private final StateColorList rules;

        private PreparedMatcher(StateColorList rules) {
            int count = rules.size();
            int[] idList = new int[MAX_TABLE_IDS];
            int distinct = count <= MAX_TABLE_RULES ? collectDistinctIds(rules, idList, MAX_TABLE_IDS) : MAX_TABLE_IDS + 1;
            if (count <= MAX_TABLE_RULES && distinct <= MAX_TABLE_IDS
                    && ((1L << distinct) * count) <= MAX_PREPARATION_OPERATIONS) {
                TableInit init = initTableMode(rules, idList, distinct);
                this.table = init.table;
                this.distinctCount = distinct;
                this.mode = init.mode;
                this.id0 = init.id0;
                this.id1 = init.id1;
                this.hashMult = init.hashMult;
                this.hashShift = init.hashShift;
                this.hashKeys = init.hashKeys;
                this.hashMasks = init.hashMasks;
                this.hashBitPos = null;
                this.longRelevant = null;
                this.longExpected = null;
                this.longRuleIndices = null;
                this.rules = null;
                this.constResult = init.table[0];
                return;
            }

            // Compact table is not built (either >16 distinct IDs, >32767 rules, or over fill budget).
            // Keep table == null so tableIdCount() == -1 and reflection contracts remain exact,
            // while still compiling up to 64 distinct IDs into a fast O(|state| + R_live) bitmask evaluator.
            this.table = null;
            this.distinctCount = -1;
            BitmaskPlan plan = buildBitmaskPlan(rules);
            if (plan == null) {
                this.mode = MODE_DIRECT;
                this.id0 = 0;
                this.id1 = 0;
                this.hashMult = 0;
                this.hashShift = 0;
                this.hashKeys = null;
                this.hashMasks = null;
                this.hashBitPos = null;
                this.longRelevant = null;
                this.longExpected = null;
                this.longRuleIndices = null;
                this.constResult = -1;
                this.rules = rules;
                return;
            }
            this.rules = null;
            this.longRelevant = plan.relevant;
            this.longExpected = plan.expected;
            this.longRuleIndices = plan.indices;
            this.constResult = plan.constResult;
            this.hashMasks = null;
            if (plan.constant) {
                this.mode = MODE_BITMASK_CONST;
                this.id0 = 0;
                this.id1 = 0;
                this.hashMult = 0;
                this.hashShift = 0;
                this.hashKeys = null;
                this.hashBitPos = null;
            } else if (plan.distinct == 1) {
                this.mode = MODE_BITMASK_1;
                this.id0 = plan.ids[0];
                this.id1 = 0;
                this.hashMult = 0;
                this.hashShift = 0;
                this.hashKeys = null;
                this.hashBitPos = null;
            } else if (plan.distinct == 2) {
                this.mode = MODE_BITMASK_2;
                this.id0 = plan.ids[0];
                this.id1 = plan.ids[1];
                this.hashMult = 0;
                this.hashShift = 0;
                this.hashKeys = null;
                this.hashBitPos = null;
            } else {
                HashSpec spec = buildHash64(plan.ids, plan.distinct);
                this.mode = spec.perfect ? MODE_BITMASK_PERFECT : MODE_BITMASK_PROBE;
                this.id0 = 0;
                this.id1 = 0;
                this.hashMult = spec.mult;
                this.hashShift = spec.shift;
                this.hashKeys = spec.keys;
                this.hashBitPos = spec.bitPos;
            }
        }

        /** Pre-validated table constructor used by {@link StateMatcherCache} to avoid scanning IDs twice. */
        private PreparedMatcher(StateColorList rules, int[] idList, int distinct) {
            TableInit init = initTableMode(rules, idList, distinct);
            this.table = init.table;
            this.distinctCount = distinct;
            this.mode = init.mode;
            this.id0 = init.id0;
            this.id1 = init.id1;
            this.hashMult = init.hashMult;
            this.hashShift = init.hashShift;
            this.hashKeys = init.hashKeys;
            this.hashMasks = init.hashMasks;
            this.hashBitPos = null;
            this.longRelevant = null;
            this.longExpected = null;
            this.longRuleIndices = null;
            this.rules = null;
            this.constResult = init.table[0];
        }

        private static final class TableInit {
            final short[] table;
            final int mode;
            final int id0;
            final int id1;
            final int hashMult;
            final int hashShift;
            final int[] hashKeys;
            final char[] hashMasks;

            TableInit(short[] table, int mode, int id0, int id1, int hashMult, int hashShift,
                    int[] hashKeys, char[] hashMasks) {
                this.table = table;
                this.mode = mode;
                this.id0 = id0;
                this.id1 = id1;
                this.hashMult = hashMult;
                this.hashShift = hashShift;
                this.hashKeys = hashKeys;
                this.hashMasks = hashMasks;
            }
        }

        private static TableInit initTableMode(StateColorList rules, int[] idList, int distinct) {
            short[] builtTable = buildTable(rules, idList, distinct);
            if (distinct == 0) {
                return new TableInit(builtTable, MODE_TABLE_CONST, 0, 0, 0, 0, null, null);
            }
            if (distinct == 1) {
                return new TableInit(builtTable, MODE_TABLE_1, idList[0], 0, 0, 0, null, null);
            }
            if (distinct == 2) {
                return new TableInit(builtTable, MODE_TABLE_2, idList[0], idList[1], 0, 0, null, null);
            }
            HashSpec spec = buildHash16(idList, distinct);
            return new TableInit(builtTable, spec.perfect ? MODE_TABLE_PERFECT : MODE_TABLE_PROBE,
                    0, 0, spec.mult, spec.shift, spec.keys, spec.masks);
        }

        private static short[] buildTable(StateColorList rules, int[] ids, int distinct) {
            int count = rules.size();
            int[] liveReq = new int[count];
            int[] liveForb = new int[count];
            int[] liveIdx = new int[count];
            int liveCount = 0;
            int defaultResult = -1;
            for (int i = 0; i < count; i++) {
                StateSpec spec = rules.specAt(i);
                int required = 0;
                int forbidden = 0;
                int specSize = spec.size();
                for (int j = 0; j < specSize; j++) {
                    int condition = spec.conditionAt(j);
                    if (condition == 0) {
                        break;
                    }
                    int bit = bitOf(ids, distinct, condition > 0 ? condition : -condition);
                    if (condition > 0) {
                        required |= 1 << bit;
                    } else {
                        forbidden |= 1 << bit;
                    }
                }
                if ((required & forbidden) != 0) {
                    // Contradictory rule: can never match any state.
                    continue;
                }
                if (required == 0 && forbidden == 0) {
                    // Wildcard matches every mask; no subsequent rule can ever win.
                    defaultResult = i;
                    break;
                }
                liveReq[liveCount] = required;
                liveForb[liveCount] = forbidden;
                liveIdx[liveCount] = i;
                liveCount++;
            }
            int size = 1 << distinct;
            short[] table = new short[size];
            Arrays.fill(table, (short) defaultResult);
            int allBits = size - 1;
            // Paint rules in reverse priority order, iterating only over free-bit submasks.
            for (int r = liveCount - 1; r >= 0; r--) {
                int req = liveReq[r];
                int free = allBits & ~(req | liveForb[r]);
                short ruleIndex = (short) liveIdx[r];
                int sub = free;
                while (true) {
                    table[req | sub] = ruleIndex;
                    if (sub == 0) {
                        break;
                    }
                    sub = (sub - 1) & free;
                }
            }
            return table;
        }

        private static final class BitmaskPlan {
            final int[] ids;
            final int distinct;
            final long[] relevant;
            final long[] expected;
            final int[] indices;
            final boolean constant;
            final int constResult;

            BitmaskPlan(int[] ids, int distinct, long[] relevant, long[] expected, int[] indices,
                    boolean constant, int constResult) {
                this.ids = ids;
                this.distinct = distinct;
                this.relevant = relevant;
                this.expected = expected;
                this.indices = indices;
                this.constant = constant;
                this.constResult = constResult;
            }
        }

        private static BitmaskPlan buildBitmaskPlan(StateColorList rules) {
            int count = rules.size();
            int[] ids = new int[MAX_BITMASK_IDS];
            int distinct = 0;
            // Grow live-rule buffers on demand so huge rule lists that hit >64 distinct IDs or an
            // early wildcard do not preallocate O(count) arrays only to discard them.
            int initialCap = count < 64 ? count : 64;
            long[] reqBuf = new long[initialCap];
            long[] forbBuf = new long[initialCap];
            int[] idxBuf = new int[initialCap];
            int liveCount = 0;
            for (int i = 0; i < count; i++) {
                StateSpec spec = rules.specAt(i);
                int specSize = spec.size();
                // Check for a self-contradictory rule before adding its IDs to the universe.
                if (isContradictory(spec, specSize)) {
                    continue;
                }
                long required = 0L;
                long forbidden = 0L;
                for (int j = 0; j < specSize; j++) {
                    int condition = spec.conditionAt(j);
                    if (condition == 0) {
                        break;
                    }
                    int id = condition > 0 ? condition : -condition;
                    int bit = bitOf(ids, distinct, id);
                    if (bit < 0) {
                        if (distinct == MAX_BITMASK_IDS) {
                            return null;
                        }
                        bit = distinct;
                        ids[distinct++] = id;
                    }
                    long mask = 1L << bit;
                    if (condition > 0) {
                        required |= mask;
                    } else {
                        forbidden |= mask;
                    }
                }
                if (liveCount == reqBuf.length) {
                    int doubled = reqBuf.length <= (count >>> 1) ? (reqBuf.length << 1) : count;
                    reqBuf = Arrays.copyOf(reqBuf, doubled);
                    forbBuf = Arrays.copyOf(forbBuf, doubled);
                    idxBuf = Arrays.copyOf(idxBuf, doubled);
                }
                reqBuf[liveCount] = required;
                forbBuf[liveCount] = forbidden;
                idxBuf[liveCount] = i;
                liveCount++;
                if (required == 0L && forbidden == 0L) {
                    // Wildcard terminates: nothing after it is reachable.
                    break;
                }
            }
            if (liveCount == 0) {
                return new BitmaskPlan(EMPTY_IDS, 0, null, null, null, true, -1);
            }
            if (liveCount == 1 && reqBuf[0] == 0L && forbBuf[0] == 0L) {
                return new BitmaskPlan(EMPTY_IDS, 0, null, null, null, true, idxBuf[0]);
            }
            long[] relevant = new long[liveCount];
            long[] expected = new long[liveCount];
            int[] indices = new int[liveCount];
            for (int i = 0; i < liveCount; i++) {
                relevant[i] = reqBuf[i] | forbBuf[i];
                expected[i] = reqBuf[i];
                indices[i] = idxBuf[i];
            }
            return new BitmaskPlan(ids, distinct, relevant, expected, indices, false, -1);
        }

        private static boolean isContradictory(StateSpec spec, int specSize) {
            for (int i = 0; i < specSize; i++) {
                int a = spec.conditionAt(i);
                if (a == 0) break;
                int negA = -a;
                for (int j = i + 1; j < specSize; j++) {
                    int b = spec.conditionAt(j);
                    if (b == 0) break;
                    if (b == negA) return true;
                }
            }
            return false;
        }

        private static final class HashSpec {
            final boolean perfect;
            final int mult;
            final int shift;
            final int[] keys;
            final char[] masks;
            final byte[] bitPos;

            HashSpec(boolean perfect, int mult, int shift, int[] keys, char[] masks, byte[] bitPos) {
                this.perfect = perfect;
                this.mult = mult;
                this.shift = shift;
                this.keys = keys;
                this.masks = masks;
                this.bitPos = bitPos;
            }
        }

        private static HashSpec buildHash16(int[] ids, int distinct) {
            int minSize = nextPow2(distinct * 2);
            int maxSize = Math.min(64, Math.max(minSize * 2, 16));
            for (int size = minSize; size <= maxSize; size <<= 1) {
                int shift = 32 - Integer.numberOfTrailingZeros(size);
                for (int m = 0; m < HASH_MULTIPLIERS.length; m++) {
                    int mult = HASH_MULTIPLIERS[m];
                    int[] keys = new int[size];
                    char[] masks = new char[size];
                    boolean collision = false;
                    for (int bit = 0; bit < distinct; bit++) {
                        int id = ids[bit];
                        int slot = (id * mult) >>> shift;
                        if (keys[slot] != 0) {
                            collision = true;
                            break;
                        }
                        keys[slot] = id;
                        masks[slot] = (char) (1 << bit);
                    }
                    if (!collision) {
                        return new HashSpec(true, mult, shift, keys, masks, null);
                    }
                }
            }
            // Linear-probing fallback (load factor <= 0.5 guarantees empty sentinel slots).
            int size = minSize;
            int shift = 32 - Integer.numberOfTrailingZeros(size);
            int mult = HASH_MULTIPLIERS[0];
            int[] keys = new int[size];
            char[] masks = new char[size];
            int slotMask = size - 1;
            for (int bit = 0; bit < distinct; bit++) {
                int id = ids[bit];
                int slot = (id * mult) >>> shift;
                while (keys[slot] != 0) {
                    slot = (slot + 1) & slotMask;
                }
                keys[slot] = id;
                masks[slot] = (char) (1 << bit);
            }
            return new HashSpec(false, mult, shift, keys, masks, null);
        }

        private static HashSpec buildHash64(int[] ids, int distinct) {
            int minSize = nextPow2(distinct * 2);
            int maxSize = Math.min(256, Math.max(minSize * 2, 32));
            for (int size = minSize; size <= maxSize; size <<= 1) {
                int shift = 32 - Integer.numberOfTrailingZeros(size);
                for (int m = 0; m < HASH_MULTIPLIERS.length; m++) {
                    int mult = HASH_MULTIPLIERS[m];
                    int[] keys = new int[size];
                    byte[] bitPos = new byte[size];
                    boolean collision = false;
                    for (int bit = 0; bit < distinct; bit++) {
                        int id = ids[bit];
                        int slot = (id * mult) >>> shift;
                        if (keys[slot] != 0) {
                            collision = true;
                            break;
                        }
                        keys[slot] = id;
                        bitPos[slot] = (byte) bit;
                    }
                    if (!collision) {
                        return new HashSpec(true, mult, shift, keys, null, bitPos);
                    }
                }
            }
            int size = minSize;
            int shift = 32 - Integer.numberOfTrailingZeros(size);
            int mult = HASH_MULTIPLIERS[0];
            int[] keys = new int[size];
            byte[] bitPos = new byte[size];
            int slotMask = size - 1;
            for (int bit = 0; bit < distinct; bit++) {
                int id = ids[bit];
                int slot = (id * mult) >>> shift;
                while (keys[slot] != 0) {
                    slot = (slot + 1) & slotMask;
                }
                keys[slot] = id;
                bitPos[slot] = (byte) bit;
            }
            return new HashSpec(false, mult, shift, keys, null, bitPos);
        }

        private static int nextPow2(int value) {
            int v = value - 1;
            v |= v >>> 1;
            v |= v >>> 2;
            v |= v >>> 4;
            v |= v >>> 8;
            v |= v >>> 16;
            return v + 1;
        }

        /**
         * Distinct-ID count of the compiled table, or -1 when this matcher has no compact table.
         * Package-private: used by {@link StateMatcherCache} for admission and weight.
         */
        int tableIdCount() {
            return distinctCount;
        }

        /**
         * Estimated object header, {@code short[]} array header, and multiplicative hash array
         * bytes for a compiled table, excluding the {@code 2 * table.length} payload itself.
         * Package-private: used by {@link StateMatcherCache} for entry weight accounting.
         */
        long tableOverheadBytes() {
            long bytes = 64L + 16L; // PreparedMatcher shell (64-bit CompressedOops) + short[] header
            if (hashKeys != null) bytes += 16L + 4L * hashKeys.length;
            if (hashMasks != null) bytes += 16L + 2L * hashMasks.length;
            return bytes;
        }

        private static int bitOf(int[] ids, int count, int id) {
            for (int i = 0; i < count; i++) {
                if (ids[i] == id) {
                    return i;
                }
            }
            return -1;
        }

        /** Returns the first matching rule index, or -1 when none matches. */
        public int matchIndex(int[] state) {
            if (state == null) {
                throw new NullPointerException("state is required");
            }
            int m = mode;
            if (m == MODE_TABLE_PERFECT) return matchTablePerfect(state);
            if (m == MODE_TABLE_1) return matchTable1(state);
            if (m == MODE_TABLE_2) return matchTable2(state);
            if (m == MODE_TABLE_CONST || m == MODE_BITMASK_CONST) return constResult;
            return matchSlow(m, state);
        }

        private int matchTable1(int[] state) {
            int target = id0;
            for (int i = 0; i < state.length; i++) {
                int entry = state[i];
                if (entry == 0) break;
                if (entry == target) return table[1];
            }
            return table[0];
        }

        private int matchTable2(int[] state) {
            int a = id0;
            int b = id1;
            int mask = 0;
            for (int i = 0; i < state.length; i++) {
                int entry = state[i];
                if (entry == 0) break;
                if (entry == a) mask |= 1;
                else if (entry == b) mask |= 2;
            }
            return table[mask];
        }

        private int matchTablePerfect(int[] state) {
            int mask = 0;
            int mult = hashMult;
            int shift = hashShift;
            int[] keys = hashKeys;
            char[] masks = hashMasks;
            for (int i = 0; i < state.length; i++) {
                int entry = state[i];
                if (entry == 0) break;
                int slot = (entry * mult) >>> shift;
                if (keys[slot] == entry) {
                    mask |= masks[slot];
                }
            }
            return table[mask];
        }

        private int matchSlow(int m, int[] state) {
            switch (m) {
                case MODE_TABLE_PROBE: {
                    int mask = 0;
                    int mult = hashMult;
                    int shift = hashShift;
                    int[] keys = hashKeys;
                    char[] masks = hashMasks;
                    int slotMask = keys.length - 1;
                    for (int i = 0; i < state.length; i++) {
                        int entry = state[i];
                        if (entry == 0) break;
                        int slot = (entry * mult) >>> shift;
                        while (true) {
                            int k = keys[slot];
                            if (k == 0) break;
                            if (k == entry) {
                                mask |= masks[slot];
                                break;
                            }
                            slot = (slot + 1) & slotMask;
                        }
                    }
                    return table[mask];
                }
                case MODE_BITMASK_1: {
                    long mask = 0L;
                    int target = id0;
                    for (int i = 0; i < state.length; i++) {
                        int entry = state[i];
                        if (entry == 0) break;
                        if (entry == target) {
                            mask = 1L;
                            break;
                        }
                    }
                    return matchBitmask(mask);
                }
                case MODE_BITMASK_2: {
                    long mask = 0L;
                    int a = id0;
                    int b = id1;
                    for (int i = 0; i < state.length; i++) {
                        int entry = state[i];
                        if (entry == 0) break;
                        if (entry == a) mask |= 1L;
                        else if (entry == b) mask |= 2L;
                    }
                    return matchBitmask(mask);
                }
                case MODE_BITMASK_PERFECT: {
                    long mask = 0L;
                    int mult = hashMult;
                    int shift = hashShift;
                    int[] keys = hashKeys;
                    byte[] pos = hashBitPos;
                    for (int i = 0; i < state.length; i++) {
                        int entry = state[i];
                        if (entry == 0) break;
                        int slot = (entry * mult) >>> shift;
                        if (keys[slot] == entry) {
                            mask |= 1L << pos[slot];
                        }
                    }
                    return matchBitmask(mask);
                }
                case MODE_BITMASK_PROBE: {
                    long mask = 0L;
                    int mult = hashMult;
                    int shift = hashShift;
                    int[] keys = hashKeys;
                    byte[] pos = hashBitPos;
                    int slotMask = keys.length - 1;
                    for (int i = 0; i < state.length; i++) {
                        int entry = state[i];
                        if (entry == 0) break;
                        int slot = (entry * mult) >>> shift;
                        while (true) {
                            int k = keys[slot];
                            if (k == 0) break;
                            if (k == entry) {
                                mask |= 1L << pos[slot];
                                break;
                            }
                            slot = (slot + 1) & slotMask;
                        }
                    }
                    return matchBitmask(mask);
                }
                default:
                    return StateMatcher.matchIndex(rules, state);
            }
        }

        private int matchBitmask(long mask) {
            long[] rel = longRelevant;
            long[] exp = longExpected;
            for (int i = 0; i < rel.length; i++) {
                if ((mask & rel[i]) == exp[i]) {
                    return longRuleIndices[i];
                }
            }
            return -1;
        }
    }
}
