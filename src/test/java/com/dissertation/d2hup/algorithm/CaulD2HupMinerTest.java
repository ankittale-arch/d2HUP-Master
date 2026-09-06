package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static com.dissertation.d2hup.algorithm.Table1Fixture.DATABASE;
import static com.dissertation.d2hup.algorithm.Table1Fixture.LEXICOGRAPHIC_OMEGA;
import static com.dissertation.d2hup.algorithm.Table1Fixture.MIN_UTILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Part 5: validates that the CAUL / pseudo-projection implementation
 * (Section 6) produces IDENTICAL output to the plain-transaction-list
 * implementation (D2HupMiner, Sections 4-5, full config). This is meant to
 * be a scalability change only, never a correctness change.
 */
class CaulD2HupMinerTest {

    private static final int MAX_ROUNDS = 3;

    @Test
    void matchesD2HupMinerOnTable1() {
        D2HupMiner.Result expected = D2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA,
                D2HupMiner.Config.full(MAX_ROUNDS));
        CaulD2HupMiner.Result actual = CaulD2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA, MAX_ROUNDS);

        assertEquals(expected.hupSet(), actual.hupSet());
        assertEquals(expected.nodesVisited(), actual.nodesVisited());
        System.out.println("[Part 5 / Table1 / lexicographic Omega] nodes visited = " + actual.nodesVisited());

        D2HupMiner.Result expectedReal = D2HupMiner.mine(DATABASE, MIN_UTILITY, D2HupMiner.Config.full(MAX_ROUNDS));
        CaulD2HupMiner.Result actualReal = CaulD2HupMiner.mine(DATABASE, MIN_UTILITY, MAX_ROUNDS);
        assertEquals(expectedReal.hupSet(), actualReal.hupSet());
        assertEquals(expectedReal.nodesVisited(), actualReal.nodesVisited());
        System.out.println("[Part 5 / Table1 / real heuristic Omega] nodes visited = " + actualReal.nodesVisited());
    }

    /**
     * A random 500-transaction sample of the real foodmart dataset (1183
     * distinct items in the sample), at a minU chosen empirically (12000)
     * to yield a non-trivial but tractable HUP set (10 patterns, 41 nodes
     * under D2HupMiner) for a same-conversation correctness comparison -
     * not a performance benchmark, which is deferred per the task scope.
     */
    @Test
    void matchesD2HupMinerOnFoodmartSample() throws IOException {
        List<Transaction> sample = loadFoodmartSample(500, 42L);
        long minU = 12000L;

        D2HupMiner.Result expected = D2HupMiner.mine(sample, minU, D2HupMiner.Config.full(MAX_ROUNDS));
        CaulD2HupMiner.Result actual = CaulD2HupMiner.mine(sample, minU, MAX_ROUNDS);

        assertFalse(expected.hupSet().isEmpty(), "sanity check: expected a non-trivial HUP set at this minU");
        assertEquals(expected.hupSet(), actual.hupSet());
        assertEquals(expected.nodesVisited(), actual.nodesVisited());

        System.out.println("[Part 5 / foodmart 500-sample, minU=" + minU + "] hupCount=" + actual.hupSet().size()
                + " nodesVisited=" + actual.nodesVisited());
    }

    private static List<Transaction> loadFoodmartSample(int sampleSize, long seed) throws IOException {
        List<Transaction> all = SPMFParser.parse(Path.of("data/foodmart_utility.txt"));
        List<Transaction> shuffled = new ArrayList<>(all);
        Collections.shuffle(shuffled, new Random(seed));
        return shuffled.subList(0, sampleSize);
    }
}
