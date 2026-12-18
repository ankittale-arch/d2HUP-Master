package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;

import static com.dissertation.d2hup.algorithm.Table1Fixture.DATABASE;
import static com.dissertation.d2hup.algorithm.Table1Fixture.MIN_UTILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Correctness harness for D2HupParallel (see its Javadoc for the
 * design argument). Verifies, at several dataset scales and across
 * several ForkJoinPool sizes (including pool size 1, which still exercises
 * the parallel code paths - task creation, materialization, merging - just
 * without real concurrency, isolating "wrong parallel design" bugs from
 * "race condition only visible under real concurrency" bugs):
 *
 * <ul>
 *   <li>the merged HUP set is IDENTICAL (not just same size) to the
 *       sequential engine's output;</li>
 *   <li>no pattern is independently emitted by more than one task (the
 *       concrete "no HUP emitted twice" check, verified on the per-task
 *       sets BEFORE they are merged into a Set that would silently hide
 *       duplicates);</li>
 *   <li>the union of per-task sets equals the full expected set (nothing
 *       missed); and</li>
 *   <li>the same number of tree nodes is visited, so handing off subtrees
 *       neither skips nor repeats work.</li>
 * </ul>
 */
class D2HupParallelCorrectnessTest {

    private static final int MAX_ROUNDS = 3;
    private static final int[] POOL_SIZES = {1, 2, 4, 8};

    @Test
    void matchesSequentialOnTable1AcrossPoolSizes() {
        CaulD2HupMiner.Result expected = CaulD2HupMiner.mine(DATABASE, MIN_UTILITY, MAX_ROUNDS);
        for (int poolSize : POOL_SIZES) {
            verify("Table1 pool=" + poolSize, DATABASE, MIN_UTILITY, expected, poolSize);
        }
    }

    @Test
    void matchesSequentialOnMediumSliceAcrossPoolSizes() throws IOException {
        List<Transaction> slice = loadFoodmart().subList(0, 2000);
        // 0.1% of the slice's own total utility (6,240,973) - known from prior investigation
        // to drive recursion to depth 13 with ~415K HUPs, a real stress case for this harness.
        long minU = 6240L;

        CaulD2HupMiner.Result expected = CaulD2HupMiner.mine(slice, minU, MAX_ROUNDS);
        System.out.println("[MediumSlice] sequential hupCount=" + expected.hupSet().size()
                + " maxDepth=" + expected.maxDepthReached());
        for (int poolSize : POOL_SIZES) {
            D2HupParallel.Result actual =
                    verify("MediumSlice pool=" + poolSize, slice, minU, expected, poolSize);
            if (poolSize > 1) {
                assertTrue(actual.perTaskStats().stream().anyMatch(t -> t.pattern().size() > 1),
                        "expected large subtrees to be split, otherwise this does not test handing them off");
            }
        }
    }

    @Test
    void matchesSequentialOnFullDatasetAcrossPoolSizesAndShowsTaskImbalance() throws IOException {
        List<Transaction> all = loadFoodmart();
        long totalUtility = 176_454_644L;
        double[] percents = {0.02, 0.01};

        for (double percent : percents) {
            long minU = Math.round(totalUtility * (percent / 100.0));
            CaulD2HupMiner.Result expected = CaulD2HupMiner.mine(all, minU, MAX_ROUNDS);
            System.out.println("[Full pct=" + percent + "] sequential hupCount=" + expected.hupSet().size());

            for (int poolSize : POOL_SIZES) {
                D2HupParallel.Result actual = verify("Full pct=" + percent + " pool=" + poolSize,
                        all, minU, expected, poolSize);

                if (poolSize == 8) {
                    reportTaskImbalance(actual);
                }
            }
        }
    }

    /** Part 1's explicit ask: confirm subtree-size imbalance actually shows up. */
    private static void reportTaskImbalance(D2HupParallel.Result result) {
        List<D2HupParallel.TaskStats> stats = new java.util.ArrayList<>(result.perTaskStats());
        stats.sort(Comparator.comparingInt(D2HupParallel.TaskStats::nodesVisited).reversed());
        System.out.println("  Task imbalance (top 5 by nodesVisited, out of " + stats.size() + " tasks):");
        for (int i = 0; i < Math.min(5, stats.size()); i++) {
            D2HupParallel.TaskStats s = stats.get(i);
            System.out.println("    pattern=" + s.pattern() + " nodesVisited=" + s.nodesVisited()
                    + " maxDepth=" + s.maxDepth() + " hupCount=" + s.hupSet().size()
                    + " wallMillis=" + s.wallMillis());
        }
        System.out.println("  Task imbalance (bottom 5):");
        for (int i = Math.max(0, stats.size() - 5); i < stats.size(); i++) {
            D2HupParallel.TaskStats s = stats.get(i);
            System.out.println("    pattern=" + s.pattern() + " nodesVisited=" + s.nodesVisited()
                    + " maxDepth=" + s.maxDepth() + " hupCount=" + s.hupSet().size()
                    + " wallMillis=" + s.wallMillis());
        }
    }

    private static D2HupParallel.Result verify(String label, List<Transaction> transactions, long minU,
                                                 CaulD2HupMiner.Result expected, int poolSize) {
        Set<Set<Integer>> expectedHups = expected.hupSet();
        ForkJoinPool pool = new ForkJoinPool(poolSize);
        try {
            D2HupParallel.Result actual = D2HupParallel.mine(transactions, minU, MAX_ROUNDS, pool);

            assertEquals(expectedHups, actual.hupSet(), label + ": HUP set mismatch");
            assertEquals(expected.nodesVisited(), actual.nodesVisited(), label + ": nodes visited");
            assertEquals(expected.maxDepthReached(), actual.maxDepthReached(), label + ": max depth");

            // "No HUP emitted twice": per-task sets must be pairwise disjoint BEFORE merging
            // (merging into hupSet, a Set, would silently absorb an accidental duplicate).
            Set<Set<Integer>> seenAcrossTasks = new HashSet<>();
            for (D2HupParallel.TaskStats stat : actual.perTaskStats()) {
                for (Set<Integer> hup : stat.hupSet()) {
                    assertTrue(seenAcrossTasks.add(hup),
                            label + ": pattern " + hup + " emitted independently by more than one task");
                }
            }
            // "Nothing missed": the disjoint union must equal the full expected set exactly.
            assertEquals(expectedHups, seenAcrossTasks,
                    label + ": union of disjoint per-task sets must equal the expected HUP set");

            System.out.println("[" + label + "] hupCount=" + actual.hupSet().size()
                    + " nodesVisited=" + actual.nodesVisited() + " tasks=" + actual.perTaskStats().size());
            return actual;
        } finally {
            pool.shutdown();
            try {
                pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static List<Transaction> loadFoodmart() throws IOException {
        return SPMFParser.parse(Path.of("data/foodmart_utility.txt"));
    }
}
