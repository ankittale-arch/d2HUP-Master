package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Compares every miner against BruteForceHUIMiner on small databases. The other
 * tests mostly compare the d2HUP variants with each other, which cannot detect a
 * mistake they all share.
 */
class RandomizedCorrectnessTest {

    private static final int MAX_ROUNDS = 3;
    private static final int DATABASES = 5_000;
    private static final long SEED = 7L;

    /**
     * Omega is (2, 1) here, so uBfpe({2}) = 20 < minU even though {1, 2} is a HUP.
     * Filtering the root by uBfpe dropped item 2 from W, and Closure then output only {1}.
     */
    @Test
    void rootClosureKeepsItemsWhoseOwnSubtreeIsPruned() {
        List<Transaction> database = List.of(transaction(new int[]{1, 2}, new long[]{55, 20}));
        long minUtility = 50L;
        Set<Set<Integer>> expected = Set.of(Set.of(1), Set.of(1, 2));

        assertEquals(expected, BruteForceHUIMiner.mine(database, minUtility));
        ForkJoinPool pool = new ForkJoinPool(2);
        try {
            mineWithAll(database, minUtility, pool)
                    .forEach((miner, actual) -> assertEquals(expected, actual, miner));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void allMinersMatchBruteForceOnRandomDatabases() {
        Random random = new Random(SEED);
        ForkJoinPool pool = new ForkJoinPool(4);
        try {
            for (int i = 0; i < DATABASES; i++) {
                List<Transaction> database = randomDatabase(random);
                long totalUtility = database.stream().mapToLong(Transaction::getTransactionUtility).sum();
                long minUtility = Math.max(1L, (long) (totalUtility * (0.05 + 0.7 * random.nextDouble())));

                Set<Set<Integer>> expected = BruteForceHUIMiner.mine(database, minUtility);
                String context = " on database #" + i + " (seed " + SEED + "), minU=" + minUtility + ": " + database;
                mineWithAll(database, minUtility, pool)
                        .forEach((miner, actual) -> assertEquals(expected, actual, () -> miner + context));

                // CAUL and the parallel version only change how the tree is searched, not which nodes it has.
                int nodes = D2HupMiner.mine(database, minUtility, D2HupMiner.Config.full(MAX_ROUNDS)).nodesVisited();
                assertEquals(nodes, CaulD2HupMiner.mine(database, minUtility, MAX_ROUNDS).nodesVisited(),
                        () -> "CAUL nodes" + context);
                assertEquals(nodes, D2HupParallel.mine(database, minUtility, MAX_ROUNDS, pool).nodesVisited(),
                        () -> "parallel nodes" + context);
            }
        } finally {
            pool.shutdown();
        }
    }

    private static Map<String, Set<Set<Integer>>> mineWithAll(List<Transaction> database, long minUtility,
                                                              ForkJoinPool pool) {
        Map<String, Set<Set<Integer>>> results = new LinkedHashMap<>();
        results.put("D2HupMiner basic",
                D2HupMiner.mine(database, minUtility, D2HupMiner.Config.basic()).hupSet());
        results.put("D2HupMiner relevance",
                D2HupMiner.mine(database, minUtility, D2HupMiner.Config.withRelevance(MAX_ROUNDS)).hupSet());
        results.put("D2HupMiner closure",
                D2HupMiner.mine(database, minUtility, D2HupMiner.Config.withClosure(MAX_ROUNDS)).hupSet());
        results.put("D2HupMiner full",
                D2HupMiner.mine(database, minUtility, D2HupMiner.Config.full(MAX_ROUNDS)).hupSet());
        results.put("CaulD2HupMiner", CaulD2HupMiner.mine(database, minUtility, MAX_ROUNDS).hupSet());
        results.put("D2HupParallel", D2HupParallel.mine(database, minUtility, MAX_ROUNDS, pool).hupSet());
        results.put("TwoPhaseTwuMiner", TwoPhaseTwuMiner.mine(database, minUtility).hupSet());
        return results;
    }

    /** 1-10 transactions over 2-8 items, at a random density between 0.3 and 0.9. */
    private static List<Transaction> randomDatabase(Random random) {
        int itemCount = 2 + random.nextInt(7);
        int transactionCount = 1 + random.nextInt(10);
        double density = 0.3 + 0.6 * random.nextDouble();

        List<Transaction> database = new ArrayList<>();
        for (int t = 0; t < transactionCount; t++) {
            List<Integer> chosen = new ArrayList<>();
            for (int item = 1; item <= itemCount; item++) {
                if (random.nextDouble() < density) {
                    chosen.add(item);
                }
            }
            if (chosen.isEmpty()) {
                chosen.add(1 + random.nextInt(itemCount));
            }
            int[] items = chosen.stream().mapToInt(Integer::intValue).toArray();
            long[] utils = new long[items.length];
            for (int i = 0; i < utils.length; i++) {
                utils[i] = 1 + random.nextInt(30);
            }
            database.add(transaction(items, utils));
        }
        return database;
    }

    private static Transaction transaction(int[] items, long[] utils) {
        long total = 0L;
        for (long u : utils) {
            total += u;
        }
        return new Transaction(items, utils, total);
    }
}
