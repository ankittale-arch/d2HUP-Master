package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * d2HUP (Section 6): the full algorithm - relevance filtering with iterative
 * tightening (Corollary 2/3), Closure (Theorem 4), and Singleton (Theorem 5)
 * - represented via CAUL and computed via pseudo projection (Algorithm 2),
 * instead of re-filtering plain transaction lists at every node the way
 * {@link D2HupMiner} does. This is a scalability change only: it must
 * produce identical output to {@code D2HupMiner.mine(..., Config.full(n))}.
 *
 * PseudoProject folds Theorem 1's per-child upper bound (uBfpe), Definition
 * 3's utility (u), Definition 2's support (s), and Corollary 2's relevance
 * bound (uBitem) into a single scan per node (Algorithm 2), rather than the
 * several separate scans D2HupMiner performs (see {@link Caul#build}). Closure
 * and Singleton then read s and u directly off the summary table instead of
 * rescanning every item of every transaction.
 */
public final class CaulD2HupMiner {

    public record Result(Set<Set<Integer>> hupSet, int nodesVisited, int maxDepthReached,
                          long setupMillis, long searchMillis, int rootRelevantCount) {
    }

    /**
     * Safety cap on Closure's non-empty-subset enumeration (2^n - 1 output patterns).
     * Kept well below 30: at n=25 this is already ~33 million Set allocations, and on
     * dense real data at low minU, |W| at a closure-satisfying node can get large - this
     * is a real, observed failure mode (OutOfMemoryError), not just a theoretical one.
     */
    private static final int MAX_CLOSURE_ITEMS = 20;

    /** Lets {@link D2HupParallel} take over a subtree instead of having it searched here. */
    @FunctionalInterface
    interface SubtreeHandOff {
        /**
         * Offered the subtree of {@code pattern + w.get(index)} before it is searched.
         * Returning true means the caller of this method must not search it.
         */
        boolean accept(Set<Integer> pattern, Caul caul, List<Integer> w, int index);
    }

    private final Omega omega;
    private final long minUtility;
    private final int maxRounds;
    /** Null unless tracing: building a line of text for every node is expensive. */
    private final Consumer<String> trace;
    private final SubtreeHandOff handOff;
    private final PatternSet hupSet = new PatternSet();
    private int nodesVisited = 0;
    private int maxDepthReached = 0;

    /** Package-private, for D2HupParallel, which gives each task a miner (and so a result set) of its own. */
    CaulD2HupMiner(Omega omega, long minUtility, int maxRounds, Consumer<String> trace, SubtreeHandOff handOff) {
        this.omega = omega;
        this.minUtility = minUtility;
        this.maxRounds = maxRounds;
        this.trace = trace;
        this.handOff = handOff;
    }

    PatternSet hupSet() {
        return hupSet;
    }

    int nodesVisited() {
        return nodesVisited;
    }

    int maxDepthReached() {
        return maxDepthReached;
    }

    public static Result mine(List<Transaction> transactions, long minUtility, int maxRounds) {
        long setupStart = System.currentTimeMillis();
        Omega omega = Omega.computeDescendingUBfpe(transactions);
        return mine(transactions, minUtility, omega, maxRounds, null, setupStart);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds) {
        return mine(transactions, minUtility, omega, maxRounds, null, System.currentTimeMillis());
    }

    /** Debug/diagnostic entry point: trace receives one line per node decision (visit, prune, closure, singleton). */
    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                               Consumer<String> trace) {
        return mine(transactions, minUtility, omega, maxRounds, trace, System.currentTimeMillis());
    }

    private static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                                Consumer<String> trace, long setupStart) {
        CaulD2HupMiner miner = new CaulD2HupMiner(omega, minUtility, maxRounds, trace,
                (pattern, caul, w, index) -> false);
        Caul root = buildRoot(omega, minUtility, transactions);
        long setupMillis = System.currentTimeMillis() - setupStart;
        long searchStart = System.currentTimeMillis();

        miner.searchRoot(root);

        long searchMillis = System.currentTimeMillis() - searchStart;
        return new Result(miner.hupSet, miner.nodesVisited, miner.maxDepthReached,
                setupMillis, searchMillis, root.summary.size());
    }

    // ------------------------------------------------------------------
    // Root construction (Fig. 3) and Algorithm 2 (PseudoProject). Both only read their inputs
    // and allocate new structures, so concurrent calls that share a parent Caul are safe.
    // ------------------------------------------------------------------

    static Caul buildRoot(Omega omega, long minUtility, List<Transaction> transactions) {
        return Caul.build(Caul.rootLists(OrderedTransaction.allOf(transactions, omega)), minUtility);
    }

    private Caul pseudoProject(Caul parent, int item) {
        int position = omega.position(item);
        List<CaulUtilityList> containing = parent.link.get(item);
        List<CaulUtilityList> projected = new ArrayList<>(containing.size());
        for (CaulUtilityList old : containing) {
            OrderedTransaction t = old.transaction;
            // Everything before the item's own index precedes it in Omega, and only those can extend it.
            int index = Arrays.binarySearch(t.positions(), 0, old.prefixLength, position);
            projected.add(new CaulUtilityList(t, old.patternUtility + t.utils()[index], index));
        }
        return Caul.build(projected, minUtility);
    }

    // ------------------------------------------------------------------
    // Corollary 3: additional tightening rounds beyond PseudoProject's single pass.
    // PseudoProject's own uBitem already IS the first round (unrestricted fpe),
    // so this performs up to (maxRounds - 1) further rounds.
    // ------------------------------------------------------------------

    private Set<Integer> tightenRelevantItems(Caul caul) {
        Set<Integer> relevant = new LinkedHashSet<>(caul.summary.keySet());
        for (int round = 1; round < maxRounds && !relevant.isEmpty(); round++) {
            Map<Integer, Long> uBitem = new HashMap<>();
            for (int j : relevant) {
                uBitem.put(j, 0L);
            }
            for (CaulUtilityList cul : caul.allTransactions) {
                int[] items = cul.transaction.items();
                long[] utils = cul.transaction.utils();
                long restrictedFpe = cul.patternUtility;
                for (int k = 0; k < cul.prefixLength; k++) {
                    if (relevant.contains(items[k])) {
                        restrictedFpe += utils[k];
                    }
                }
                for (int k = 0; k < cul.prefixLength; k++) {
                    if (relevant.contains(items[k])) {
                        uBitem.merge(items[k], restrictedFpe, Long::sum);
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
    // DFS over the Caul-represented tree.
    // ------------------------------------------------------------------

    /** Searches the whole tree, except subtrees that are handed off. */
    void searchRoot(Caul root) {
        nodesVisited++;
        log(() -> "ROOT pattern={} relevantCandidates=" + root.summary.size());
        // buildRoot already applied one round of relevance filtering (uBitem(i, {})).
        // Corollary 3's further tightening rounds are only run at internal nodes.
        processNode(Set.of(), root, false);
    }

    /** Searches the subtree rooted at pattern + item, where caul represents pattern. */
    void searchChild(Set<Integer> pattern, Caul caul, int item) {
        Caul.SummaryEntry entry = caul.summary.get(item);
        nodesVisited++;
        Set<Integer> childPattern = new LinkedHashSet<>(pattern);
        childPattern.add(item);
        if (entry.u() >= minUtility) {
            hupSet.add(childPattern);
        }
        log(() -> "pattern=" + pattern + " depth=" + pattern.size() + " item=" + item
                + " -> RECURSE into " + childPattern + " (uBfpe=" + entry.uBfpe()
                + " u=" + entry.u() + " s=" + entry.s() + ")");
        processNode(childPattern, pseudoProject(caul, item), true);
    }

    private void processNode(Set<Integer> pattern, Caul caul, boolean allowTightening) {
        maxDepthReached = Math.max(maxDepthReached, pattern.size());

        Set<Integer> relevant = (allowTightening && maxRounds > 1)
                ? tightenRelevantItems(caul)
                : new LinkedHashSet<>(caul.summary.keySet());
        if (relevant.isEmpty()) {
            log(() -> "pattern=" + pattern + " depth=" + pattern.size()
                    + " relevant W is empty -> no children");
            return;
        }

        List<Integer> w = new ArrayList<>(relevant);
        w.sort(Comparator.comparingInt(omega::position));

        int support = caul.support();

        if (isClosureSatisfied(minUtility, w, caul, support)) {
            log(() -> "pattern=" + pattern + " depth=" + pattern.size() + " support=" + support
                    + " W=" + w + " -> CLOSURE satisfied, outputting " + ((1L << w.size()) - 1)
                    + " subsets without recursing");
            outputAllNonEmptySubsets(pattern, w, hupSet);
            return;
        }
        if (isSingletonSatisfied(minUtility, w, caul)) {
            Set<Integer> combined = new LinkedHashSet<>(pattern);
            combined.addAll(w);
            log(() -> "pattern=" + pattern + " depth=" + pattern.size() + " support=" + support
                    + " W=" + w + " -> SINGLETON satisfied, outputting " + combined + " only");
            hupSet.add(combined);
            return;
        }

        for (int index = 0; index < w.size(); index++) {
            int item = w.get(index);
            long uBfpe = caul.summary.get(item).uBfpe();
            if (uBfpe < minUtility) {
                log(() -> "pattern=" + pattern + " depth=" + pattern.size() + " item=" + item
                        + " -> PRUNED (Theorem 1: uBfpe(" + childDescription(pattern, item) + ")="
                        + uBfpe + " < minU=" + minUtility + ")");
                continue;
            }
            if (!handOff.accept(pattern, caul, w, index)) {
                searchChild(pattern, caul, item);
            }
        }
    }

    private void log(Supplier<String> line) {
        if (trace != null) {
            trace.accept(line.get());
        }
    }

    private static String childDescription(Set<Integer> pattern, int item) {
        Set<Integer> preview = new LinkedHashSet<>(pattern);
        preview.add(item);
        return preview.toString();
    }

    // ------------------------------------------------------------------
    // Theorem 4 (Closure) and Theorem 5 (Singleton), read off the summary table.
    // ------------------------------------------------------------------

    /** Theorem 4. */
    private static boolean isClosureSatisfied(long minUtility, List<Integer> w, Caul caul, int support) {
        for (int item : w) {
            Caul.SummaryEntry e = caul.summary.get(item);
            if (e.s() != support || e.u() < minUtility) {
                return false;
            }
        }
        return true;
    }

    /**
     * Theorem 5. With every item of W in every transaction, u({i} u X) = u(X) + i's own utility,
     * so each item's utility, and u(W u X), follow from the summary table and u(X).
     */
    private static boolean isSingletonSatisfied(long minUtility, List<Integer> w, Caul caul) {
        int support = caul.support();
        for (int item : w) {
            if (caul.summary.get(item).s() != support) {
                return false;
            }
        }
        long patternUtility = 0L;
        for (CaulUtilityList cul : caul.allTransactions) {
            patternUtility += cul.patternUtility;
        }
        long combinedUtility = patternUtility;
        long minPerItem = Long.MAX_VALUE;
        for (int item : w) {
            long itemUtility = caul.summary.get(item).u() - patternUtility;
            combinedUtility += itemUtility;
            minPerItem = Math.min(minPerItem, itemUtility);
        }
        return combinedUtility >= minUtility && combinedUtility < minUtility + minPerItem;
    }

    /** Theorem 4's output step, writing into the given sink. */
    private static void outputAllNonEmptySubsets(Set<Integer> pattern, List<Integer> w, Set<Set<Integer>> sink) {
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
            sink.add(combined);
        }
    }
}
