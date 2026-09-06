package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/**
 * Parallel d2HUP: spawns one independent task per root-level child of the
 * reverse set enumeration tree (Section 4.1). Each task materializes its
 * child's CAUL via the ordinary sequential pseudo projection (Algorithm 2,
 * Section 6.3), then hands its now-exclusively-owned subtree to the
 * unmodified sequential engine ({@link CaulD2HupMiner}). See
 * docs/parallel-correctness.md for the full argument; in short:
 * {@link CaulD2HupMiner#pseudoProject} never mutates its parent Caul and
 * always allocates entirely new structures for its result, so N concurrent
 * calls to pseudoProject(root, item_i, ...) for distinct root items i are
 * already data-race-free - that result IS the "materialized, exclusively
 * owned" Caul the parallel design needs, with no extra copy step required.
 * Everything below that point runs single-threaded, unchanged.
 *
 * Uses a ForkJoinPool with work-stealing (one RecursiveAction per root
 * child) because Theorem 1 pruning makes subtree sizes wildly uneven - some
 * root children resolve to almost nothing, others explore thousands of
 * nodes (see {@link TaskStats}, which is reported precisely to make this
 * imbalance visible).
 */
public final class D2HupParallel {

    /**
     * Per-root-child task diagnostics: lets callers confirm and measure workload imbalance,
     * and - via hupSet - verify that different tasks' output sets are pairwise disjoint (no
     * pattern independently rediscovered by two tasks) before they get merged into the final
     * result, which is the concrete "no HUP emitted twice" correctness check.
     */
    public record TaskStats(int item, int nodesVisited, int maxDepth, Set<Set<Integer>> hupSet, long wallMillis) {
    }

    public record Result(Set<Set<Integer>> hupSet, int nodesVisited, int maxDepthReached,
                          long setupMillis, long searchMillis, int rootRelevantCount,
                          List<TaskStats> perTaskStats) {
    }

    private D2HupParallel() {
    }

    public static Result mine(List<Transaction> transactions, long minUtility, int maxRounds, int parallelism) {
        return mine(transactions, minUtility, Omega.computeDescendingUBfpe(transactions), maxRounds, parallelism);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                               int parallelism) {
        ForkJoinPool pool = new ForkJoinPool(parallelism);
        try {
            return mine(transactions, minUtility, omega, maxRounds, pool);
        } finally {
            // awaitTermination (not just shutdown) so a caller that constructs many of these
            // back-to-back (e.g. a benchmark sweeping pool sizes) never has one pool's worker
            // threads still winding down while the next pool's threads start - that thread
            // oversubscription previously produced wildly inconsistent timings.
            pool.shutdown();
            try {
                pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public static Result mine(List<Transaction> transactions, long minUtility, int maxRounds, ForkJoinPool pool) {
        return mine(transactions, minUtility, Omega.computeDescendingUBfpe(transactions), maxRounds, pool);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                               ForkJoinPool pool) {
        long setupStart = System.currentTimeMillis();
        Caul root = CaulD2HupMiner.buildRoot(omega, minUtility, transactions);
        long setupMillis = System.currentTimeMillis() - setupStart;

        long searchStart = System.currentTimeMillis();

        Set<Set<Integer>> hupSet = new LinkedHashSet<>();
        int nodesVisited = 1; // the root itself
        int maxDepthReached = 0;
        List<TaskStats> perTaskStats = new ArrayList<>();

        List<Integer> w = new ArrayList<>(root.summary.keySet());
        w.sort(Comparator.comparingInt(omega::position));

        if (!w.isEmpty()) {
            int support = root.support();
            if (CaulD2HupMiner.isClosureSatisfied(minUtility, w, root, support)) {
                // Degenerate case: the whole tree resolves at the root itself. Nothing to
                // parallelize - matches what the sequential engine would also do here.
                CaulD2HupMiner.outputAllNonEmptySubsets(Set.of(), w, hupSet);
            } else if (CaulD2HupMiner.isSingletonSatisfied(minUtility, w, root)) {
                hupSet.add(new LinkedHashSet<>(w));
            } else {
                List<RootChildTask> tasks = new ArrayList<>();
                for (int item : w) {
                    Caul.SummaryEntry entry = root.summary.get(item);
                    if (entry.uBfpe() < minUtility) {
                        continue; // Theorem 1 pruning - identical to the sequential engine's own check
                    }
                    tasks.add(new RootChildTask(omega, minUtility, maxRounds, root, item, entry));
                }

                pool.invoke(new TaskGroup(tasks));

                for (RootChildTask t : tasks) {
                    hupSet.addAll(t.localHupSet);
                    nodesVisited += t.localNodesVisited;
                    maxDepthReached = Math.max(maxDepthReached, t.localMaxDepth);
                    perTaskStats.add(new TaskStats(t.item, t.localNodesVisited, t.localMaxDepth,
                            t.localHupSet, t.wallMillis));
                }
            }
        }

        long searchMillis = System.currentTimeMillis() - searchStart;
        return new Result(hupSet, nodesVisited, maxDepthReached, setupMillis, searchMillis,
                root.summary.size(), perTaskStats);
    }

    private static final class TaskGroup extends RecursiveAction {
        private final List<RootChildTask> tasks;

        TaskGroup(List<RootChildTask> tasks) {
            this.tasks = tasks;
        }

        @Override
        protected void compute() {
            invokeAll(tasks);
        }
    }

    /**
     * One independent top-level task: owns exactly the subtree rooted at pattern {item}.
     * Materializes its own Caul via the ordinary pseudoProject call (see class Javadoc for
     * why this is already an independent, exclusively-owned structure), then defers entirely
     * to the unmodified sequential engine for everything below that point.
     */
    private static final class RootChildTask extends RecursiveAction {
        private final Omega omega;
        private final long minUtility;
        private final int maxRounds;
        private final Caul root;
        private final int item;
        private final Caul.SummaryEntry rootEntry;

        volatile Set<Set<Integer>> localHupSet = Set.of();
        volatile int localNodesVisited;
        volatile int localMaxDepth;
        volatile long wallMillis;

        RootChildTask(Omega omega, long minUtility, int maxRounds, Caul root, int item,
                      Caul.SummaryEntry rootEntry) {
            this.omega = omega;
            this.minUtility = minUtility;
            this.maxRounds = maxRounds;
            this.root = root;
            this.item = item;
            this.rootEntry = rootEntry;
        }

        @Override
        protected void compute() {
            long start = System.currentTimeMillis();

            List<Integer> candidates = itemsBefore(omega, omega.position(item));
            // "Materialization": pseudoProject already allocates a brand-new, independent Caul
            // sharing no mutable state with `root` or any sibling task - see
            // docs/parallel-correctness.md. This IS the task's exclusively-owned subtree.
            Caul childCaul = CaulD2HupMiner.pseudoProject(omega, minUtility, root, item, candidates);

            Set<Integer> pattern = new LinkedHashSet<>();
            pattern.add(item);

            CaulD2HupMiner.SubtreeResult sub =
                    CaulD2HupMiner.mineSubtree(omega, minUtility, maxRounds, pattern, childCaul);

            Set<Set<Integer>> hups = new LinkedHashSet<>(sub.hupSet());
            if (rootEntry.u() >= minUtility) {
                hups.add(pattern); // matches the sequential loop's own per-child HUP check
            }

            localHupSet = hups;
            localNodesVisited = sub.nodesVisited();
            localMaxDepth = sub.maxDepthReached();
            wallMillis = System.currentTimeMillis() - start;
        }
    }

    private static List<Integer> itemsBefore(Omega omega, int headPosition) {
        List<Integer> result = new ArrayList<>();
        for (int pos = 0; pos < headPosition; pos++) {
            result.add(omega.itemAt(pos));
        }
        return result;
    }
}
