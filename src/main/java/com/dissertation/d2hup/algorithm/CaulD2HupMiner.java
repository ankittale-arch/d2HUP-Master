package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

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
 * several separate scans D2HupMiner performs. Closure and Singleton then
 * read s and u directly off the summary table instead of rescanning
 * transactions, except for Singleton's u(W u X) and per-item totals, which
 * inherently need every item in W at once.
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

    private final Omega omega;
    private final long minUtility;
    private final int maxRounds;
    private final Consumer<String> trace;
    private final Set<Set<Integer>> hupSet = new LinkedHashSet<>();
    private int nodesVisited = 0;
    private int maxDepthReached = 0;

    private CaulD2HupMiner(Omega omega, long minUtility, int maxRounds, Consumer<String> trace) {
        this.omega = omega;
        this.minUtility = minUtility;
        this.maxRounds = maxRounds;
        this.trace = trace;
    }

    /** Package-private, for D2HupParallel: the sequential engine's result for one independently-run subtree. */
    record SubtreeResult(Set<Set<Integer>> hupSet, int nodesVisited, int maxDepthReached) {
    }

    /**
     * Package-private, for D2HupParallel: runs the unmodified sequential DFS engine starting
     * from an already-materialized (pattern, caul) pair, e.g. a root child produced by
     * {@link #pseudoProject}. This is exactly what the sequential loop in {@link #processNode}
     * does for every non-root child, just entered directly instead of via recursion from the
     * root - see docs/parallel-correctness.md for why this is safe to call concurrently for
     * different siblings sharing the same (already fully built, read-only) parent Caul.
     */
    static SubtreeResult mineSubtree(Omega omega, long minUtility, int maxRounds,
                                      Set<Integer> startPattern, Caul startCaul) {
        CaulD2HupMiner miner = new CaulD2HupMiner(omega, minUtility, maxRounds, s -> {
        });
        miner.nodesVisited = 1;
        miner.processNode(startPattern, startCaul, true);
        return new SubtreeResult(miner.hupSet, miner.nodesVisited, miner.maxDepthReached);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, int maxRounds) {
        long setupStart = System.currentTimeMillis();
        Omega omega = Omega.computeDescendingUBfpe(transactions);
        return mine(transactions, minUtility, omega, maxRounds, s -> {
        }, setupStart);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds) {
        return mine(transactions, minUtility, omega, maxRounds, s -> {
        }, System.currentTimeMillis());
    }

    /** Debug/diagnostic entry point: trace receives one line per node decision (visit, prune, closure, singleton). */
    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                               Consumer<String> trace) {
        return mine(transactions, minUtility, omega, maxRounds, trace, System.currentTimeMillis());
    }

    private static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                                Consumer<String> trace, long setupStart) {
        CaulD2HupMiner miner = new CaulD2HupMiner(omega, minUtility, maxRounds, trace);
        Caul root = buildRoot(omega, minUtility, transactions);
        long setupMillis = System.currentTimeMillis() - setupStart;
        long searchStart = System.currentTimeMillis();

        miner.nodesVisited++;
        trace.accept("ROOT pattern={} relevantCandidates=" + root.summary.size());
        // buildRoot already applied one round of relevance filtering (uBitem(i, {})).
        // Corollary 3's further tightening rounds are only run at internal nodes.
        miner.processNode(Set.of(), root, false);

        long searchMillis = System.currentTimeMillis() - searchStart;
        return new Result(miner.hupSet, miner.nodesVisited, miner.maxDepthReached,
                setupMillis, searchMillis, root.summary.size());
    }

    // ------------------------------------------------------------------
    // Root construction (Fig. 3): one scan, filtering out globally irrelevant items.
    // ------------------------------------------------------------------

    /** Package-private, for D2HupParallel: builds T Scaul({}) from scratch (Fig. 3). Pure, no shared state. */
    static Caul buildRoot(Omega omega, long minUtility, List<Transaction> transactions) {
        Map<Integer, Long> s = new HashMap<>();
        Map<Integer, Long> u = new HashMap<>();
        Map<Integer, Long> uBfpe = new HashMap<>();
        for (int pos = 0; pos < omega.size(); pos++) {
            int item = omega.itemAt(pos);
            long si = 0L;
            long ui = 0L;
            long bound = 0L;
            for (Transaction t : transactions) {
                if (!t.contains(item)) {
                    continue;
                }
                si++;
                ui += t.utilityOf(item);
                bound += Omega.singletonFullPrefixExtensionUtility(item, omega, t);
            }
            s.put(item, si);
            u.put(item, ui);
            uBfpe.put(item, bound);
        }

        // Relevance must use uBitem, not uBfpe: an item whose own subtree is prunable can still
        // occur in HUPs with items after it in Omega, and Closure/Singleton rely on W being complete.
        // processNode applies the uBfpe check separately when deciding which children to visit.
        Map<Integer, Long> uBitem = Omega.rootUBitem(transactions);
        Set<Integer> relevant = new LinkedHashSet<>();
        for (int pos = 0; pos < omega.size(); pos++) {
            int item = omega.itemAt(pos);
            if (uBitem.getOrDefault(item, 0L) >= minUtility) {
                relevant.add(item);
            }
        }

        List<CaulUtilityList> allTransactions = new ArrayList<>();
        Map<Integer, List<CaulUtilityList>> link = new HashMap<>();
        for (Transaction t : transactions) {
            boolean anyRelevant = false;
            for (int item : t.getItems()) {
                if (relevant.contains(item)) {
                    anyRelevant = true;
                    break;
                }
            }
            if (!anyRelevant) {
                continue;
            }
            CaulUtilityList entry = new CaulUtilityList(t, 0L);
            allTransactions.add(entry);
            for (int item : t.getItems()) {
                if (relevant.contains(item)) {
                    link.computeIfAbsent(item, k -> new ArrayList<>()).add(entry);
                }
            }
        }

        Map<Integer, Caul.SummaryEntry> summary = new HashMap<>();
        for (int item : relevant) {
            summary.put(item, new Caul.SummaryEntry(s.get(item), u.get(item),
                    uBitem.get(item), uBfpe.get(item)));
        }

        return new Caul(allTransactions, link, summary);
    }

    // ------------------------------------------------------------------
    // Algorithm 2: PseudoProject.
    // ------------------------------------------------------------------

    /**
     * Package-private, for D2HupParallel: Algorithm 2 (PseudoProject). Pure function of its
     * arguments - only reads parent (never mutates it) and allocates entirely new structures
     * for the result, which is exactly why concurrent calls with the same parent but different
     * item are safe (see docs/parallel-correctness.md).
     */
    static Caul pseudoProject(Omega omega, long minUtility, Caul parent, int item, List<Integer> candidatesAscending) {
        Map<Integer, Long> s = new HashMap<>();
        Map<Integer, Long> u = new HashMap<>();
        Map<Integer, Long> uBfpe = new HashMap<>();
        Map<Integer, Long> uBitem = new HashMap<>();
        for (int j : candidatesAscending) {
            s.put(j, 0L);
            u.put(j, 0L);
            uBfpe.put(j, 0L);
            uBitem.put(j, 0L);
        }

        List<CaulUtilityList> allTransactions = new ArrayList<>();
        Map<Integer, List<CaulUtilityList>> link = new HashMap<>();

        for (CaulUtilityList old : parent.link.getOrDefault(item, List.of())) {
            Transaction t = old.transaction;
            long newPatternUtility = old.patternUtility + t.utilityOf(item);
            CaulUtilityList projected = new CaulUtilityList(t, newPatternUtility);
            allTransactions.add(projected);

            long sigma = newPatternUtility;
            for (int j : candidatesAscending) {
                if (!t.contains(j)) {
                    continue;
                }
                long ujt = t.utilityOf(j);
                s.merge(j, 1L, Long::sum);
                u.merge(j, ujt + newPatternUtility, Long::sum);
                sigma += ujt;
                uBfpe.merge(j, sigma, Long::sum);
            }
            for (int j : candidatesAscending) {
                if (!t.contains(j)) {
                    continue;
                }
                uBitem.merge(j, sigma, Long::sum);
                link.computeIfAbsent(j, k -> new ArrayList<>()).add(projected);
            }
        }

        Set<Integer> relevant = new LinkedHashSet<>();
        for (int j : candidatesAscending) {
            if (uBitem.get(j) >= minUtility) {
                relevant.add(j);
            }
        }

        Map<Integer, Caul.SummaryEntry> summary = new HashMap<>();
        for (int j : relevant) {
            summary.put(j, new Caul.SummaryEntry(s.get(j), u.get(j), uBitem.get(j), uBfpe.get(j)));
        }

        return new Caul(allTransactions, link, summary);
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
                Transaction t = cul.transaction;
                long restrictedFpe = cul.patternUtility;
                for (int j : relevant) {
                    if (t.contains(j)) {
                        restrictedFpe += t.utilityOf(j);
                    }
                }
                for (int j : relevant) {
                    if (t.contains(j)) {
                        uBitem.merge(j, restrictedFpe, Long::sum);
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

    private void processNode(Set<Integer> pattern, Caul caul, boolean allowTightening) {
        maxDepthReached = Math.max(maxDepthReached, pattern.size());

        Set<Integer> relevant = (allowTightening && maxRounds > 1)
                ? tightenRelevantItems(caul)
                : new LinkedHashSet<>(caul.summary.keySet());
        if (relevant.isEmpty()) {
            trace.accept("pattern=" + pattern + " depth=" + pattern.size()
                    + " relevant W is empty -> no children");
            return;
        }

        List<Integer> w = new ArrayList<>(relevant);
        w.sort(Comparator.comparingInt(omega::position));

        int support = caul.support();

        if (isClosureSatisfied(minUtility, w, caul, support)) {
            trace.accept("pattern=" + pattern + " depth=" + pattern.size() + " support=" + support
                    + " W=" + w + " -> CLOSURE satisfied, outputting " + ((1L << w.size()) - 1)
                    + " subsets without recursing");
            outputAllNonEmptySubsets(pattern, w, hupSet);
            return;
        }
        if (isSingletonSatisfied(minUtility, w, caul)) {
            Set<Integer> combined = new LinkedHashSet<>(pattern);
            combined.addAll(w);
            trace.accept("pattern=" + pattern + " depth=" + pattern.size() + " support=" + support
                    + " W=" + w + " -> SINGLETON satisfied, outputting " + combined + " only");
            hupSet.add(combined);
            return;
        }

        for (int item : w) {
            Caul.SummaryEntry entry = caul.summary.get(item);
            if (entry.uBfpe() < minUtility) {
                trace.accept("pattern=" + pattern + " depth=" + pattern.size() + " item=" + item
                        + " -> PRUNED (Theorem 1: uBfpe(" + (childDescription(pattern, item)) + ")="
                        + entry.uBfpe() + " < minU=" + minUtility + ")");
                continue;
            }
            nodesVisited++;
            Set<Integer> childPattern = new LinkedHashSet<>(pattern);
            childPattern.add(item);
            if (entry.u() >= minUtility) {
                hupSet.add(childPattern);
            }
            trace.accept("pattern=" + pattern + " depth=" + pattern.size() + " item=" + item
                    + " -> RECURSE into " + childPattern + " (uBfpe=" + entry.uBfpe()
                    + " u=" + entry.u() + " s=" + entry.s() + ")");

            List<Integer> candidates = itemsBefore(omega.position(item));
            Caul child = pseudoProject(omega, minUtility, caul, item, candidates);
            processNode(childPattern, child, true);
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

    /** Package-private, for D2HupParallel: Theorem 4, read directly off the summary table. */
    static boolean isClosureSatisfied(long minUtility, List<Integer> w, Caul caul, int support) {
        for (int item : w) {
            Caul.SummaryEntry e = caul.summary.get(item);
            if (e.s() != support || e.u() < minUtility) {
                return false;
            }
        }
        return true;
    }

    /** Package-private, for D2HupParallel: Theorem 5, read directly off the summary table. */
    static boolean isSingletonSatisfied(long minUtility, List<Integer> w, Caul caul) {
        int support = caul.support();
        for (int item : w) {
            if (caul.summary.get(item).s() != support) {
                return false;
            }
        }
        long combinedUtility = 0L;
        long[] perItemTotal = new long[w.size()];
        for (CaulUtilityList cul : caul.allTransactions) {
            combinedUtility += cul.patternUtility;
            for (int idx = 0; idx < w.size(); idx++) {
                long iu = cul.transaction.utilityOf(w.get(idx));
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

    /** Package-private, for D2HupParallel: Theorem 4's output step, writing into the given sink. */
    static void outputAllNonEmptySubsets(Set<Integer> pattern, List<Integer> w, Set<Set<Integer>> sink) {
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

    private List<Integer> itemsBefore(int headPosition) {
        List<Integer> result = new ArrayList<>();
        for (int pos = 0; pos < headPosition; pos++) {
            result.add(omega.itemAt(pos));
        }
        return result;
    }
}
