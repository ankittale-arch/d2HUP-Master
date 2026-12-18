package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The imposed ordering Omega of items (Definition 5). A single, fixed, total
 * order over all items in the database, used throughout a run of d2HUP to
 * define "before" (i ~ j), prefix extensions (Definition 6/7), and the
 * reverse set enumeration tree structure (Section 4.1).
 */
public final class Omega {

    private final int[] order;
    private final Map<Integer, Integer> position;

    private Omega(int[] order) {
        this.order = order;
        this.position = new HashMap<>();
        for (int i = 0; i < order.length; i++) {
            position.put(order[i], i);
        }
    }

    /** Builds Omega explicitly from a given item sequence (earliest first). */
    public static Omega explicit(int... itemsInOrder) {
        return new Omega(itemsInOrder.clone());
    }

    /**
     * Computes Omega as items sorted in descending order of a bootstrap
     * uBfpe({i}) (Theorem 1). This only affects search order and pruning
     * power, never correctness. Note that uBfpe({i}) is NOT uBitem(i, {}):
     * see {@link #rootUBitem}.
     *
     * uBfpe({i}) is itself defined relative to "items before i in Omega",
     * so this is a two-step bootstrap: first compute it under the natural
     * ascending item-id order (the order SPMF transactions already use),
     * then fix Omega as the descending sort of those bootstrap values. The
     * definitive per-item summary used by the root node of the search
     * (s(i), u(i), uBfpe(i)) is then recomputed under this final Omega by
     * the caller (see D2HupMiner#buildRootSummary), since the bootstrap
     * values are only used to determine the ordering itself.
     */
    public static Omega computeDescendingUBfpe(List<Transaction> transactions) {
        TreeSet<Integer> distinct = new TreeSet<>();
        for (Transaction t : transactions) {
            for (int item : t.getItems()) {
                distinct.add(item);
            }
        }
        Omega bootstrap = new Omega(distinct.stream().mapToInt(Integer::intValue).toArray());

        Map<Integer, Long> bootstrapUBfpe = new HashMap<>();
        for (int item : bootstrap.order) {
            long bound = 0L;
            for (Transaction t : transactions) {
                if (!t.contains(item)) {
                    continue;
                }
                bound += singletonFullPrefixExtensionUtility(item, bootstrap, t);
            }
            bootstrapUBfpe.put(item, bound);
        }

        List<Integer> sorted = new ArrayList<>(distinct);
        sorted.sort(Comparator.<Integer>comparingLong(bootstrapUBfpe::get).reversed()
                .thenComparingInt(i -> i));
        return new Omega(sorted.stream().mapToInt(Integer::intValue).toArray());
    }

    /**
     * u(fpe({item}, t), t): the utility, in transaction t, of item plus every
     * item in t that precedes it in the given ordering (Theorem 1's bound
     * for the singleton pattern {item}).
     */
    static long singletonFullPrefixExtensionUtility(int item, Omega omega, Transaction t) {
        long total = 0L;
        int[] items = t.getItems();
        long[] utils = t.getItemUtils();
        int itemPosition = omega.position(item);
        for (int idx = 0; idx < items.length; idx++) {
            int j = items[idx];
            if (j == item || omega.position(j) < itemPosition) {
                total += utils[idx];
            }
        }
        return total;
    }

    /**
     * uBitem(i, {}) for every item i: Corollary 2's relevance bound at the root. The full prefix
     * extension of the empty pattern in t is all of t, so this is the item's transaction-weighted
     * utility. It bounds every pattern containing i, whereas uBfpe({i}) only bounds patterns in
     * which i comes last in Omega, so only this bound may decide which items are relevant at the root.
     */
    static Map<Integer, Long> rootUBitem(List<Transaction> transactions) {
        Map<Integer, Long> uBitem = new HashMap<>();
        for (Transaction t : transactions) {
            long total = 0L;
            for (long util : t.getItemUtils()) {
                total += util;
            }
            for (int item : t.getItems()) {
                uBitem.merge(item, total, Long::sum);
            }
        }
        return uBitem;
    }

    public int position(int item) {
        Integer p = position.get(item);
        if (p == null) {
            throw new IllegalArgumentException("Item " + item + " is not present in Omega");
        }
        return p;
    }

    public boolean precedes(int i, int j) {
        return position(i) < position(j);
    }

    public int size() {
        return order.length;
    }

    public int itemAt(int index) {
        return order[index];
    }

    @Override
    public String toString() {
        return Arrays.toString(order);
    }
}
