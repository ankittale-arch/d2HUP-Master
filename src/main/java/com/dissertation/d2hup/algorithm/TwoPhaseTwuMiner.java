package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A naive, classic two-phase, candidate-generation baseline for high utility
 * itemset mining, used only as a "something to compare against" for the
 * dissertation's evaluation - not optimized.
 *
 * Phase 1: level-wise (Apriori-style) candidate generation, pruned by the
 * Transaction-Weighted Utilization (TWU) anti-monotone measure: TWU(X) is
 * the sum of transactionUtility(t) over every transaction t containing X.
 * Since u(X) &lt;= TWU(X) always (X's utility in t is part of t's total
 * transaction utility), TWU(X) &lt; minUtility safely prunes X and all its
 * supersets (TWU is anti-monotone: X subset of Y implies TS(Y) subset of
 * TS(X), so TWU(Y) &lt;= TWU(X)).
 *
 * Phase 2: a single rescan of the database computes the exact utility
 * (Definition 3) of every itemset that survived Phase 1's TWU pruning at
 * any level, outputting those with utility &gt;= minUtility.
 */
public final class TwoPhaseTwuMiner {

    /** Thrown when the search is abandoned because it exceeded a safety cap - candidate explosion or a wall-clock deadline. */
    public static final class AbortedException extends RuntimeException {
        public AbortedException(String message) {
            super(message);
        }
    }

    public record Result(Set<Set<Integer>> hupSet, int candidatesGenerated, int maxPatternLength,
                          int level1SurvivorCount, long setupMillis, long searchMillis) {
    }

    private TwoPhaseTwuMiner() {
    }

    public static Result mine(List<Transaction> transactions, long minUtility) {
        return mine(transactions, minUtility, Long.MAX_VALUE, Integer.MAX_VALUE);
    }

    /**
     * @param deadlineMillis        wall-clock budget for the whole run; exceeding it throws AbortedException
     * @param maxCandidatesPerLevel safety cap on candidates generated at any single level (classic Apriori-style
     *                              candidate explosion is exactly what this baseline is expected to hit at low minU)
     */
    public static Result mine(List<Transaction> transactions, long minUtility,
                               long deadlineMillis, int maxCandidatesPerLevel) {
        long deadline = safeAdd(System.currentTimeMillis(), deadlineMillis);
        long setupStart = System.currentTimeMillis();

        List<TxnView> txns = new ArrayList<>(transactions.size());
        for (Transaction t : transactions) {
            txns.add(new TxnView(t));
        }

        Map<Integer, Long> twu1 = new HashMap<>();
        for (TxnView t : txns) {
            for (int item : t.items) {
                twu1.merge(item, t.transactionUtility, Long::sum);
            }
        }

        List<Set<Integer>> currentLevel = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : twu1.entrySet()) {
            if (e.getValue() >= minUtility) {
                currentLevel.add(new TreeSet<>(Set.of(e.getKey())));
            }
        }
        int level1Survivors = currentLevel.size();
        long setupMillis = System.currentTimeMillis() - setupStart;
        long searchStart = System.currentTimeMillis();

        List<Set<Integer>> allCandidates = new ArrayList<>(currentLevel);
        int level = 1;

        while (!currentLevel.isEmpty()) {
            checkDeadline(deadline);
            List<Set<Integer>> nextLevelCandidates = generateCandidates(currentLevel, level);
            if (nextLevelCandidates.size() > maxCandidatesPerLevel) {
                throw new AbortedException("Candidate explosion at level " + (level + 1) + ": "
                        + nextLevelCandidates.size() + " candidates (cap " + maxCandidatesPerLevel + ")");
            }
            if (nextLevelCandidates.isEmpty()) {
                break;
            }

            List<Set<Integer>> survivors = new ArrayList<>();
            int checked = 0;
            for (Set<Integer> cand : nextLevelCandidates) {
                if ((++checked & 0x3FF) == 0) {
                    checkDeadline(deadline);
                }
                if (computeTwu(cand, txns) >= minUtility) {
                    survivors.add(cand);
                }
            }
            if (survivors.isEmpty()) {
                break;
            }
            allCandidates.addAll(survivors);
            currentLevel = survivors;
            level++;
        }

        Set<Set<Integer>> hupSet = new LinkedHashSet<>();
        int maxLen = 0;
        int checked = 0;
        for (Set<Integer> cand : allCandidates) {
            if ((++checked & 0x3FF) == 0) {
                checkDeadline(deadline);
            }
            if (computeUtility(cand, txns) >= minUtility) {
                hupSet.add(cand);
                maxLen = Math.max(maxLen, cand.size());
            }
        }

        long searchMillis = System.currentTimeMillis() - searchStart;
        return new Result(hupSet, allCandidates.size(), maxLen, level1Survivors, setupMillis, searchMillis);
    }

    private static long safeAdd(long a, long b) {
        long sum = a + b;
        return sum < a ? Long.MAX_VALUE : sum; // guard against overflow when b is Long.MAX_VALUE
    }

    private static void checkDeadline(long deadline) {
        if (System.currentTimeMillis() > deadline) {
            throw new AbortedException("Exceeded wall-clock deadline");
        }
    }

    /** Classic Apriori-gen: join (k)-itemsets sharing their first k-1 items, then prune by the subset test. */
    private static List<Set<Integer>> generateCandidates(List<Set<Integer>> prevLevel, int prevK) {
        List<List<Integer>> sortedPrev = new ArrayList<>(prevLevel.size());
        for (Set<Integer> s : prevLevel) {
            List<Integer> l = new ArrayList<>(s);
            Collections.sort(l);
            sortedPrev.add(l);
        }
        Set<List<Integer>> prevAsSortedLists = new HashSet<>(sortedPrev);

        Set<Set<Integer>> candidates = new LinkedHashSet<>();
        int n = sortedPrev.size();
        for (int i = 0; i < n; i++) {
            List<Integer> a = sortedPrev.get(i);
            for (int j = i + 1; j < n; j++) {
                List<Integer> b = sortedPrev.get(j);
                boolean samePrefix = true;
                for (int k = 0; k < prevK - 1; k++) {
                    if (!a.get(k).equals(b.get(k))) {
                        samePrefix = false;
                        break;
                    }
                }
                if (!samePrefix) {
                    continue;
                }
                int lastA = a.get(prevK - 1);
                int lastB = b.get(prevK - 1);
                if (lastA == lastB) {
                    continue;
                }
                TreeSet<Integer> candidate = new TreeSet<>(a);
                candidate.add(lastB);
                if (candidate.size() != prevK + 1) {
                    continue;
                }
                if (allSubsetsPresent(candidate, prevAsSortedLists)) {
                    candidates.add(candidate);
                }
            }
        }
        return new ArrayList<>(candidates);
    }

    private static boolean allSubsetsPresent(Set<Integer> candidate, Set<List<Integer>> prevAsSortedLists) {
        List<Integer> items = new ArrayList<>(candidate);
        int n = items.size();
        for (int skip = 0; skip < n; skip++) {
            List<Integer> subset = new ArrayList<>(n - 1);
            for (int i = 0; i < n; i++) {
                if (i != skip) {
                    subset.add(items.get(i));
                }
            }
            if (!prevAsSortedLists.contains(subset)) {
                return false;
            }
        }
        return true;
    }

    private static long computeTwu(Set<Integer> itemset, List<TxnView> txns) {
        long total = 0L;
        for (TxnView t : txns) {
            if (t.containsAll(itemset)) {
                total += t.transactionUtility;
            }
        }
        return total;
    }

    private static long computeUtility(Set<Integer> itemset, List<TxnView> txns) {
        long total = 0L;
        for (TxnView t : txns) {
            if (t.containsAll(itemset)) {
                for (int item : itemset) {
                    total += t.utilityOf(item);
                }
            }
        }
        return total;
    }

    private static final class TxnView {
        final int[] items;
        final long[] utils;
        final long transactionUtility;
        private final Set<Integer> itemSet;

        TxnView(Transaction t) {
            this.items = t.getItems();
            this.utils = t.getItemUtils();
            this.transactionUtility = t.getTransactionUtility();
            this.itemSet = new HashSet<>();
            for (int i : items) {
                itemSet.add(i);
            }
        }

        boolean containsAll(Set<Integer> itemset) {
            return itemSet.containsAll(itemset);
        }

        long utilityOf(int item) {
            for (int i = 0; i < items.length; i++) {
                if (items[i] == item) {
                    return utils[i];
                }
            }
            return 0L;
        }
    }
}
