package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountedCompleter;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;

/**
 * Parallel d2HUP: searches disjoint subtrees of the reverse set enumeration
 * tree (Section 4.1) in separate tasks, each with the same engine as the
 * sequential version ({@link CaulD2HupMiner}).
 *
 * Every child of the root that survives pruning becomes a task. Theorem 1
 * pruning makes those subtrees wildly uneven (on foodmart at 0.01% a single
 * one holds about two thirds of all nodes), so a running task also hands off
 * child subtrees as new tasks whenever its own queue is nearly empty, i.e.
 * when idle threads have taken what was there. The division into tasks
 * therefore differs between runs; the nodes visited and the result do not.
 *
 * This is safe because tasks share no mutable state: pseudo projection only
 * reads the parent's CAUL, which never changes once built, and each task
 * collects into its own result set. It finds each pattern exactly once
 * because a subtree is either handed off or searched in place, never both,
 * and different subtrees hold different patterns.
 */
public final class D2HupParallel {

    /**
     * One task's share of the work. {@code pattern} is the root of the subtree it was given (a single
     * item for the tasks created at the tree's root); the counts exclude subtrees it handed off.
     * The hupSets of different tasks are disjoint. Tasks are listed in order of completion.
     */
    public record TaskStats(Set<Integer> pattern, int nodesVisited, int maxDepth, Set<Set<Integer>> hupSet,
                            long wallMillis) {
    }

    public record Result(Set<Set<Integer>> hupSet, int nodesVisited, int maxDepthReached,
                          long setupMillis, long searchMillis, int rootRelevantCount,
                          List<TaskStats> perTaskStats) {
    }

    /** A child subtree is only handed off if at least this many items can still extend it. */
    private static final int MIN_ITEMS_TO_HAND_OFF = 6;
    /** A task hands off work while its thread has fewer than about this many tasks waiting. */
    private static final int MAX_QUEUED = 3;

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
        long setupStart = System.currentTimeMillis();
        return mine(transactions, minUtility, Omega.computeDescendingUBfpe(transactions), maxRounds, pool, setupStart);
    }

    public static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                               ForkJoinPool pool) {
        return mine(transactions, minUtility, omega, maxRounds, pool, System.currentTimeMillis());
    }

    /** As in CaulD2HupMiner, setupMillis includes computing Omega unless the caller supplied it. */
    private static Result mine(List<Transaction> transactions, long minUtility, Omega omega, int maxRounds,
                                ForkJoinPool pool, long setupStart) {
        Caul root = CaulD2HupMiner.buildRoot(omega, minUtility, transactions);
        long setupMillis = System.currentTimeMillis() - setupStart;

        long searchStart = System.currentTimeMillis();

        Search search = new Search(omega, minUtility, maxRounds);
        RootTask rootTask = new RootTask(search, root);
        pool.invoke(rootTask);

        // The root itself is not a task of its own in the statistics. It only has patterns if the whole
        // tree was resolved there by Closure or Singleton, and then there are no other tasks.
        PatternSet hupSet = rootTask.miner.hupSet();
        int nodesVisited = rootTask.miner.nodesVisited();
        int maxDepthReached = rootTask.miner.maxDepthReached();
        List<TaskStats> perTaskStats = new ArrayList<>();
        for (FinishedTask task : search.finished) {
            CaulD2HupMiner miner = task.miner();
            hupSet.addAllFrom(miner.hupSet());
            nodesVisited += miner.nodesVisited();
            maxDepthReached = Math.max(maxDepthReached, miner.maxDepthReached());
            perTaskStats.add(new TaskStats(task.pattern(), miner.nodesVisited(), miner.maxDepthReached(),
                    miner.hupSet(), task.wallMillis()));
        }

        long searchMillis = System.currentTimeMillis() - searchStart;
        return new Result(hupSet, nodesVisited, maxDepthReached, setupMillis, searchMillis,
                root.summary.size(), perTaskStats);
    }

    private record FinishedTask(Set<Integer> pattern, CaulD2HupMiner miner, long wallMillis) {
    }

    /** What all tasks of one run have in common. */
    private record Search(Omega omega, long minUtility, int maxRounds, Queue<FinishedTask> finished) {
        Search(Omega omega, long minUtility, int maxRounds) {
            this(omega, minUtility, maxRounds, new ConcurrentLinkedQueue<>());
        }

        CaulD2HupMiner newMiner(CaulD2HupMiner.SubtreeHandOff handOff) {
            return new CaulD2HupMiner(omega, minUtility, maxRounds, null, handOff);
        }
    }

    /**
     * Tasks are CountedCompleters because a task never needs its subtasks' results: it can finish
     * without waiting for them, and {@code pool.invoke} returns once the last one is done.
     */
    private abstract static class SearchTask extends CountedCompleter<Void> {
        final Search search;

        SearchTask(CountedCompleter<?> parent, Search search) {
            super(parent);
            this.search = search;
        }

        void fork(Set<Integer> pattern, Caul caul, int item) {
            addToPendingCount(1);
            new SubtreeTask(this, search, pattern, caul, item).fork();
        }
    }

    /** Processes the root node, turning every child that survives pruning into a task. */
    private static final class RootTask extends SearchTask {
        private final transient Caul root;
        private final transient CaulD2HupMiner miner;

        RootTask(Search search, Caul root) {
            super(null, search);
            this.root = root;
            this.miner = search.newMiner((pattern, caul, w, index) -> {
                fork(pattern, caul, w.get(index));
                return true;
            });
        }

        @Override
        public void compute() {
            miner.searchRoot(root);
            tryComplete();
        }
    }

    /** Searches the subtree rooted at pattern + item, where caul represents pattern. */
    private static final class SubtreeTask extends SearchTask {
        private final Set<Integer> pattern;
        private final transient Caul caul;
        private final int item;

        SubtreeTask(CountedCompleter<?> parent, Search search, Set<Integer> pattern, Caul caul, int item) {
            super(parent, search);
            this.pattern = pattern;
            this.caul = caul;
            this.item = item;
        }

        @Override
        public void compute() {
            long start = System.currentTimeMillis();
            CaulD2HupMiner miner = search.newMiner(this::handOffIfWorthwhile);
            miner.searchChild(pattern, caul, item);

            Set<Integer> subtreeRoot = new LinkedHashSet<>(pattern);
            subtreeRoot.add(item);
            search.finished.add(new FinishedTask(subtreeRoot, miner, System.currentTimeMillis() - start));
            tryComplete();
        }

        /**
         * The child at {@code index} can only be extended by the {@code index} relevant items before it,
         * so its subtree has at most 2^index nodes: early children are never worth a task.
         */
        private boolean handOffIfWorthwhile(Set<Integer> parentPattern, Caul parentCaul, List<Integer> w, int index) {
            if (index < MIN_ITEMS_TO_HAND_OFF || ForkJoinTask.getSurplusQueuedTaskCount() >= MAX_QUEUED) {
                return false;
            }
            fork(parentPattern, parentCaul, w.get(index));
            return true;
        }
    }
}
