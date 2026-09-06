package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Naive high utility itemset miner used ONLY to validate correctness of the
 * real d2HUP algorithm on small datasets. Enumerates every subset of the
 * distinct items in the database and computes its exact utility per
 * Definition 3 of Liu, Wang, Fung (TKDE 2015): for a pattern X,
 * u(X) = sum over transactions t containing X of sum over i in X of u(i, t).
 *
 * Exponential in the number of distinct items - not intended for real
 * datasets such as foodmart.
 */
public final class BruteForceHUIMiner {

    /** Guard against accidentally running on a dataset with too many distinct items. */
    private static final int MAX_ITEMS = 30;

    private BruteForceHUIMiner() {
    }

    public static Set<Set<Integer>> mine(List<Transaction> transactions, long minUtility) {
        TreeSet<Integer> distinctItems = new TreeSet<>();
        for (Transaction t : transactions) {
            for (int item : t.getItems()) {
                distinctItems.add(item);
            }
        }

        int n = distinctItems.size();
        if (n > MAX_ITEMS) {
            throw new IllegalArgumentException(
                    "BruteForceHUIMiner is exponential and only intended for tiny datasets; "
                            + "got " + n + " distinct items (limit " + MAX_ITEMS + ")");
        }

        List<Integer> items = new ArrayList<>(distinctItems);
        Set<Set<Integer>> hupSet = new LinkedHashSet<>();

        for (long mask = 1; mask < (1L << n); mask++) {
            Set<Integer> candidate = new TreeSet<>();
            for (int i = 0; i < n; i++) {
                if ((mask & (1L << i)) != 0) {
                    candidate.add(items.get(i));
                }
            }
            long utility = utilityOf(candidate, transactions);
            if (utility >= minUtility) {
                hupSet.add(candidate);
            }
        }

        return hupSet;
    }

    /** Computes u(X) per Definition 3(b): sum of u(X, t) over all t containing X. */
    static long utilityOf(Set<Integer> itemset, List<Transaction> transactions) {
        long total = 0L;
        for (Transaction t : transactions) {
            if (contains(t, itemset)) {
                for (int item : itemset) {
                    total += t.utilityOf(item);
                }
            }
        }
        return total;
    }

    private static boolean contains(Transaction t, Set<Integer> itemset) {
        for (int item : itemset) {
            if (!t.contains(item)) {
                return false;
            }
        }
        return true;
    }
}
