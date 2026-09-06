package com.dissertation.d2hup.algorithm;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static com.dissertation.d2hup.algorithm.Table1Fixture.DATABASE;
import static com.dissertation.d2hup.algorithm.Table1Fixture.EXPECTED_HUP_SET;
import static com.dissertation.d2hup.algorithm.Table1Fixture.LEXICOGRAPHIC_OMEGA;
import static com.dissertation.d2hup.algorithm.Table1Fixture.MIN_UTILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates each incremental part of d2HUP against the paper's Table 1
 * worked example (Sections 4 and 5). Two Omega orderings are exercised
 * throughout:
 * <ul>
 *   <li>the real production Omega (descending uBitem heuristic, Section 5),
 *       which is what {@link D2HupMiner#mine(java.util.List, long, D2HupMiner.Config)}
 *       uses by default and is NOT the alphabetical order the paper's Fig. 1/2
 *       happen to use for illustration; and</li>
 *   <li>Omega forced to the paper's own lexicographic order (a,b,c,d,e,f,g),
 *       used specifically to cross-check node-by-node against the paper's
 *       literal trace (bitmask node ids 0,4,6,8,10,16,24,32,64).</li>
 * </ul>
 * Both must always produce the exact HUP set; only the lexicographic-Omega
 * runs are expected to match the paper's literal node ids.
 */
class D2HupMinerTest {

    @Test
    void part1_basicUpperBoundPruning() {
        D2HupMiner.Result result = D2HupMiner.mine(DATABASE, MIN_UTILITY, D2HupMiner.Config.basic());
        assertEquals(EXPECTED_HUP_SET, result.hupSet());
        assertTrue(result.nodesVisited() < 128,
                "expected some pruning versus the full 128-node tree, got " + result.nodesVisited());
        System.out.println("[Part 1 / real heuristic Omega] nodes visited = " + result.nodesVisited());

        D2HupMiner.Result lex = D2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA, D2HupMiner.Config.basic());
        assertEquals(EXPECTED_HUP_SET, lex.hupSet());
        System.out.println("[Part 1 / lexicographic Omega] nodes visited = " + lex.nodesVisited()
                + ", ids = " + sortedIds(lex));
    }

    @Test
    void part2_relevanceFilteringVisitsNoMoreNodesThanPart1() {
        D2HupMiner.Config config = D2HupMiner.Config.withRelevance(3);
        D2HupMiner.Result result = D2HupMiner.mine(DATABASE, MIN_UTILITY, config);
        assertEquals(EXPECTED_HUP_SET, result.hupSet());

        D2HupMiner.Result part1 = D2HupMiner.mine(DATABASE, MIN_UTILITY, D2HupMiner.Config.basic());
        assertTrue(result.nodesVisited() <= part1.nodesVisited(),
                "Part 2 should visit no more nodes than Part 1 on the same (real heuristic) Omega, got "
                        + result.nodesVisited() + " vs " + part1.nodesVisited());
        System.out.println("[Part 2 / real heuristic Omega] nodes visited = " + result.nodesVisited()
                + " (Part 1 was " + part1.nodesVisited() + ")");

        D2HupMiner.Result lex = D2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA, config);
        assertEquals(EXPECTED_HUP_SET, lex.hupSet());
        System.out.println("[Part 2 / lexicographic Omega] nodes visited = " + lex.nodesVisited()
                + ", ids = " + sortedIds(lex));
    }

    @Test
    void part3_closureResolvesNodes6And10And24WithoutExpandingTheirSubtrees() {
        D2HupMiner.Config config = D2HupMiner.Config.withClosure(3);
        D2HupMiner.Result result = D2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA, config);

        assertEquals(EXPECTED_HUP_SET, result.hupSet());

        Set<Long> ids = sortedIds(result);
        assertTrue(ids.containsAll(Set.of(0L, 4L, 6L, 8L, 10L, 16L, 24L, 32L, 64L)),
                "expected nodes 0,4,6,8,10,16,24,32,64 to all be visited, got " + ids);
        // Node 7 ({a,b,c}) must NOT be visited: Closure at Node 6 resolves it directly.
        assertFalse(ids.contains(7L), "Node 7 should be resolved by Closure at Node 6, not visited: " + ids);
        // Node 11 ({a,b,d}) must NOT be visited: Closure at Node 10 resolves it directly.
        assertFalse(ids.contains(11L), "Node 11 should be resolved by Closure at Node 10, not visited: " + ids);
        // Node 64 ({g}) cannot yet be resolved by Closure alone: u({a,g})=6 < minU fails Closure's
        // per-item check even though the combined {a,b,c,d,e,g}=30 passes, so its subtree (e.g.
        // Node 80 = {e,g}, since uBfpe({e,g})=30 >= minU) is still explored without Singleton (Part 4).
        assertTrue(result.nodesVisited() > 9,
                "without Singleton, Node 64's subtree must still be explored, so total should exceed 9, got "
                        + result.nodesVisited());

        System.out.println("[Part 3 / lexicographic Omega] nodes visited = " + result.nodesVisited() + ", ids = " + ids);
        System.out.println("[Part 3] as expected, without Singleton this exceeds the paper's final count of 9 "
                + "because Node 64's subtree is still explored - Part 4 resolves this.");
    }

    /**
     * With Singleton enabled, Node 8 ({d}) resolves ITSELF via Theorem 5:
     * W = {a,b} (c already excluded by relevance filtering), both have full
     * support relative to TS({d}) = {t3,t4,t5}, and minU=30 <= u({a,b,d})=31
     * < minU + min(sum u(a,t), sum u(b,t)) = 30 + min(6,9) = 36. This is
     * verified three independent ways: direct Definition 3 computation from
     * Table 1, BruteForceHUIMiner, and the paper's own Fig. 2 table for
     * Node 8 (u[a]=22, u[b]=25, matching this derivation exactly).
     *
     * The paper's own Fig. 2 walkthrough instead shows DFS recursing into
     * Node 10 ({b,d}) and resolving via Closure there - one node later than
     * Theorem 5, applied literally, actually allows. The HUP set produced is
     * identical either way (both resolve to {a,b,d} among others); only the
     * node count differs: 8 here vs. the paper's illustrative 9
     * (0,4,6,8,10,16,24,32,64). This implementation follows the theorem as
     * stated rather than under-applying it to match the figure.
     */
    @Test
    void part4_singletonIsCorrectAndSlightlyOutperformsThePapersIllustrativeTrace() {
        D2HupMiner.Config config = D2HupMiner.Config.full(3);
        D2HupMiner.Result result = D2HupMiner.mine(DATABASE, MIN_UTILITY, LEXICOGRAPHIC_OMEGA, config);

        assertEquals(EXPECTED_HUP_SET, result.hupSet());

        // Node 10 is absent: Singleton at Node 8 itself already resolves {a,b,d}
        // (see class-level Javadoc), one node earlier than the paper's Fig. 2 trace.
        Set<Long> expectedIds = Set.of(0L, 4L, 6L, 8L, 16L, 24L, 32L, 64L);
        assertEquals(expectedIds, sortedIds(result));
        assertEquals(8, result.nodesVisited());

        System.out.println("[Part 4 / lexicographic Omega] nodes visited = " + result.nodesVisited()
                + ", ids = " + sortedIds(result)
                + " (one fewer than the paper's illustrative 9 - see Javadoc: Singleton legitimately"
                + " resolves Node 8 directly instead of recursing to Node 10)");

        D2HupMiner.Result real = D2HupMiner.mine(DATABASE, MIN_UTILITY, config);
        assertEquals(EXPECTED_HUP_SET, real.hupSet());
        System.out.println("[Part 4 / real heuristic Omega] nodes visited = " + real.nodesVisited());
    }

    private static Set<Long> sortedIds(D2HupMiner.Result result) {
        return new TreeSet<>(result.visitedNodeIds());
    }
}
