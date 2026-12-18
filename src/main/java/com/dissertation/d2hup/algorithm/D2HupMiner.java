package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * d2HUP (Liu, Wang, Fung, TKDE 2015): direct discovery of high utility
 * patterns by depth-first search of a reverse set enumeration tree, pruned
 * by utility upper bounding (Theorem 1), relevance filtering (Corollary 2,
 * iteratively tightened per Corollary 3), and two lookahead shortcuts
 * (Closure, Theorem 4; Singleton, Theorem 5).
 *
 * This is the "plain transaction list" implementation (Sections 4 and 5):
 * T S(pat(N)) is represented and filtered as a simple List&lt;Transaction&gt;
 * at every node, matching Algorithm 1 directly. It does not yet use the
 * CAUL data structure / pseudo projection of Section 6.
 *
 * Each technique is individually toggleable via {@link Config} so that the
 * incremental parts of the algorithm can be validated and compared against
 * each other.
 */
public final class D2HupMiner {

    public record Config(boolean relevanceFiltering, int maxRounds, boolean closure, boolean singleton) {

        /** Theorem 1 pruning only - no relevance filtering, no lookahead. */
        public static Config basic() {
            return new Config(false, 1, false, false);
        }

        /** Adds relevance filtering (Corollary 2) with iterative tightening (Corollary 3) up to maxRounds. */
        public static Config withRelevance(int maxRounds) {
            return new Config(true, maxRounds, false, false);
        }

        /** Adds the Closure lookahead (Theorem 4) on top of relevance filtering. */
        public static Config withClosure(int maxRounds) {
            return new Config(true, maxRounds, true, false);
        }

        /** The full algorithm: relevance filtering, Closure, and Singleton (Theorem 5). */
        public static Config full(int maxRounds) {
            return new Config(true, maxRounds, true, true);
        }
    }

    public record Result(Set<Set<Integer>> hupSet, int nodesVisited, List<Long> visitedNodeIds) {
    }

    private record RootItemStats(long support, long utility, long uBfpe) {
    }

    /**
     * Safety cap on Closure's non-empty-subset enumeration (2^n - 1 output patterns).
     * Kept well below 30: at n=25 this is already ~33 million Set allocations, and on
     * dense real data at low minU, |W| at a closure-satisfying node can get large - this
     * is a real, observed failure mode (OutOfMemoryError), not just a theoretical one.
     */
    private static final int MAX_CLOSURE_ITEMS = 20;

    private final Omega omega;
    private final long minUtility;
    private final Config config;

    private final Set<Set<Integer>> hupSet = new LinkedHashSet<>();
    private int nodesVisited = 0;
    private final List<Long> visitedNodeIds = new ArrayList<>();

    private D2HupMiner(Omega omega, long minUtility, Config config) {
        this.omega = omega;
        this.minUtility = minUtility;
        this.config = config;
    }

    /** Mines using Omega computed by the descending-uBitem heuristic (Section 5). */
    public static Result mine(List<Transaction> transactions, long minUtility, Config config) {
        return mine(transactions, minUtility, Omega.computeDescendingUBfpe(transactions), config);
    }

    /** Mines using an explicitly supplied Omega (e.g. to reproduce a specific worked example). */
    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, Config config) {
        D2HupMiner miner = new D2HupMiner(omega, minUtility, config);
        miner.run(transactions);
        return new Result(miner.hupSet, miner.nodesVisited, miner.visitedNodeIds);
    }

    // ------------------------------------------------------------------
    // Root (Node 0): Algorithm 1, line 1.
    // ------------------------------------------------------------------

    private void run(List<Transaction> transactions) {
        Map<Integer, RootItemStats> rootStats = buildRootSummary(transactions);
        recordVisit(Set.of());

        List<Integer> rootItems = itemsBefore(omega.size());
        Set<Integer> relevant = config.relevanceFiltering()
                ? filterByRootUBitem(rootItems, transactions)
                : new LinkedHashSet<>(rootItems);

        processNode(Set.of(), relevant, transactions, (item, childTs) -> rootStats.get(item).uBfpe());
    }

    private Map<Integer, RootItemStats> buildRootSummary(List<Transaction> transactions) {
        Map<Integer, RootItemStats> stats = new HashMap<>();
        for (int pos = 0; pos < omega.size(); pos++) {
            int item = omega.itemAt(pos);
            long s = 0L;
            long u = 0L;
            long bound = 0L;
            for (Transaction t : transactions) {
                if (!t.contains(item)) {
                    continue;
                }
                s++;
                u += t.utilityOf(item);
                bound += Omega.singletonFullPrefixExtensionUtility(item, omega, t);
            }
            stats.put(item, new RootItemStats(s, u, bound));
        }
        return stats;
    }

    /** Corollary 2 at the root. Uses uBitem, not uBfpe - see {@link Omega#rootUBitem}. */
    private Set<Integer> filterByRootUBitem(List<Integer> items, List<Transaction> transactions) {
        Map<Integer, Long> uBitem = Omega.rootUBitem(transactions);
        Set<Integer> result = new LinkedHashSet<>();
        for (int item : items) {
            if (uBitem.getOrDefault(item, 0L) >= minUtility) {
                result.add(item);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Internal nodes: DFS subroutine, Algorithm 1 lines 4-15.
    // ------------------------------------------------------------------

    private void dfs(Set<Integer> pattern, int headPosition, List<Transaction> ts) {
        recordVisit(pattern);

        if (utilityOfPattern(pattern, ts) >= minUtility) {
            hupSet.add(new LinkedHashSet<>(pattern));
        }

        List<Integer> candidates = itemsBefore(headPosition);
        Set<Integer> relevant = config.relevanceFiltering()
                ? computeRelevantItems(pattern, headPosition, ts, candidates)
                : new LinkedHashSet<>(candidates);

        processNode(pattern, relevant, ts, (item, childTs) -> {
            Set<Integer> childPattern = new LinkedHashSet<>(pattern);
            childPattern.add(item);
            return uBfpe(childPattern, omega.position(item), childTs);
        });
    }

    @FunctionalInterface
    private interface ChildBoundFn {
        long bound(int item, List<Transaction> childTs);
    }

    /** Shared logic for a node once its relevant-item set W is known: closure, singleton, or recurse. */
    private void processNode(Set<Integer> pattern, Set<Integer> relevant, List<Transaction> ts, ChildBoundFn childBoundFn) {
        if (relevant.isEmpty()) {
            return;
        }
        List<Integer> w = sortedByOmega(relevant);

        if (config.closure() && isClosureSatisfied(pattern, w, ts)) {
            outputAllNonEmptySubsets(pattern, w);
            return;
        }
        if (config.singleton() && isSingletonSatisfied(pattern, w, ts)) {
            Set<Integer> combined = new LinkedHashSet<>(pattern);
            combined.addAll(w);
            hupSet.add(combined);
            return;
        }

        for (int item : w) {
            List<Transaction> childTs = filterContaining(ts, item);
            if (childTs.isEmpty()) {
                continue;
            }
            long bound = childBoundFn.bound(item, childTs);
            if (bound >= minUtility) {
                Set<Integer> childPattern = new LinkedHashSet<>(pattern);
                childPattern.add(item);
                dfs(childPattern, omega.position(item), childTs);
            }
        }
    }

    // ------------------------------------------------------------------
    // Corollary 2 / 3: relevance filtering with iterative tightening.
    // ------------------------------------------------------------------

    private Set<Integer> computeRelevantItems(Set<Integer> pattern, int headPosition,
                                               List<Transaction> ts, List<Integer> candidates) {
        Set<Integer> relevant = new LinkedHashSet<>(candidates);
        for (int round = 0; round < config.maxRounds() && !relevant.isEmpty(); round++) {
            Map<Integer, Long> uBitem = new HashMap<>();
            for (int item : relevant) {
                uBitem.put(item, 0L);
            }
            for (Transaction t : ts) {
                long fpeVal = fpeUtility(pattern, headPosition, t, relevant);
                for (int j : t.getItems()) {
                    if (relevant.contains(j)) {
                        uBitem.merge(j, fpeVal, Long::sum);
                    }
                }
            }
            List<Integer> toRemove = new ArrayList<>();
            for (Map.Entry<Integer, Long> e : uBitem.entrySet()) {
                if (e.getValue() < minUtility) {
                    toRemove.add(e.getKey());
                }
            }
            if (toRemove.isEmpty()) {
                break;
            }
            relevant.removeAll(toRemove);
        }
        return relevant;
    }

    // ------------------------------------------------------------------
    // Theorem 4 (Closure) and Theorem 5 (Singleton).
    // ------------------------------------------------------------------

    private boolean isClosureSatisfied(Set<Integer> pattern, List<Integer> w, List<Transaction> ts) {
        if (!hasFullSupport(w, ts)) {
            return false;
        }
        for (int item : w) {
            if (extendedUtility(pattern, item, ts) < minUtility) {
                return false;
            }
        }
        return true;
    }

    private boolean isSingletonSatisfied(Set<Integer> pattern, List<Integer> w, List<Transaction> ts) {
        if (!hasFullSupport(w, ts)) {
            return false;
        }
        long combinedUtility = 0L;
        long[] perItemTotal = new long[w.size()];
        for (Transaction t : ts) {
            combinedUtility += utilityOfPattern(pattern, t);
            for (int idx = 0; idx < w.size(); idx++) {
                long iu = t.utilityOf(w.get(idx));
                combinedUtility += iu;
                perItemTotal[idx] += iu;
            }
        }
        long minPerItem = Long.MAX_VALUE;
        for (long v : perItemTotal) {
            minPerItem = Math.min(minPerItem, v);
        }
        return combinedUtility >= minUtility && combinedUtility < minUtility + minPerItem;
    }

    /** True iff every item in w occurs in every transaction of ts (i.e. s({i} u X) = s(X) for all i in w). */
    private boolean hasFullSupport(List<Integer> w, List<Transaction> ts) {
        for (Transaction t : ts) {
            for (int item : w) {
                if (!t.contains(item)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** u({item} u pattern), assuming item occurs in every transaction of ts (full support already checked). */
    private long extendedUtility(Set<Integer> pattern, int item, List<Transaction> ts) {
        long total = 0L;
        for (Transaction t : ts) {
            total += utilityOfPattern(pattern, t) + t.utilityOf(item);
        }
        return total;
    }

    private void outputAllNonEmptySubsets(Set<Integer> pattern, List<Integer> w) {
        int n = w.size();
        if (n > MAX_CLOSURE_ITEMS) {
            throw new IllegalStateException(
                    "Closure fired with " + n + " relevant items; subset enumeration capped at "
                            + MAX_CLOSURE_ITEMS);
        }
        for (long mask = 1; mask < (1L << n); mask++) {
            Set<Integer> combined = new LinkedHashSet<>(pattern);
            for (int i = 0; i < n; i++) {
                if ((mask & (1L << i)) != 0) {
                    combined.add(w.get(i));
                }
            }
            hupSet.add(combined);
        }
    }

    // ------------------------------------------------------------------
    // Theorem 1: basic utility upper bound via full prefix extension.
    // ------------------------------------------------------------------

    /** uBfpe(pattern): sum over ts of u(fpe(pattern, t), t), Theorem 1. */
    private long uBfpe(Set<Integer> pattern, int headPosition, List<Transaction> ts) {
        long total = 0L;
        for (Transaction t : ts) {
            total += fpeUtility(pattern, headPosition, t, null);
        }
        return total;
    }

    /**
     * u(fpe(pattern, t), t), optionally restricted (Corollary 3's fpe') to
     * only count "before pattern" items that are still in allowedBeforeItems
     * (null means no restriction: the plain Theorem 1 / Definition 7 fpe).
     */
    private long fpeUtility(Set<Integer> pattern, int headPosition, Transaction t, Set<Integer> allowedBeforeItems) {
        long total = 0L;
        int[] items = t.getItems();
        long[] utils = t.getItemUtils();
        for (int idx = 0; idx < items.length; idx++) {
            int j = items[idx];
            if (pattern.contains(j)) {
                total += utils[idx];
            } else if (omega.position(j) < headPosition
                    && (allowedBeforeItems == null || allowedBeforeItems.contains(j))) {
                total += utils[idx];
            }
        }
        return total;
    }

    private long utilityOfPattern(Set<Integer> pattern, List<Transaction> ts) {
        long total = 0L;
        for (Transaction t : ts) {
            total += utilityOfPattern(pattern, t);
        }
        return total;
    }

    private long utilityOfPattern(Set<Integer> pattern, Transaction t) {
        long total = 0L;
        for (int item : pattern) {
            total += t.utilityOf(item);
        }
        return total;
    }

    // ------------------------------------------------------------------
    // Small helpers.
    // ------------------------------------------------------------------

    private List<Transaction> filterContaining(List<Transaction> ts, int item) {
        List<Transaction> result = new ArrayList<>();
        for (Transaction t : ts) {
            if (t.contains(item)) {
                result.add(t);
            }
        }
        return result;
    }

    private List<Integer> itemsBefore(int headPosition) {
        List<Integer> result = new ArrayList<>();
        for (int pos = 0; pos < headPosition; pos++) {
            result.add(omega.itemAt(pos));
        }
        return result;
    }

    private List<Integer> sortedByOmega(Collection<Integer> items) {
        List<Integer> list = new ArrayList<>(items);
        list.sort(Comparator.comparingInt(omega::position));
        return list;
    }

    /** Node id = sum of 2^position(item), matching Fig. 1/2's bitmask node numbering (only tracked for Omega.size() <= 62). */
    private void recordVisit(Set<Integer> pattern) {
        nodesVisited++;
        if (omega.size() <= 62) {
            long id = 0L;
            for (int item : pattern) {
                id |= (1L << omega.position(item));
            }
            visitedNodeIds.add(id);
        }
    }
}
