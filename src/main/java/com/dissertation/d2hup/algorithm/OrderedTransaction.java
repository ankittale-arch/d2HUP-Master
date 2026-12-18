package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A transaction with its items in Omega order. Every "items of t before i" in the paper is then
 * simply a prefix of these arrays, so a scan touches only items that occur in the transaction.
 * The arrays are parallel, and {@code positions} (the items' positions in Omega) is ascending.
 */
record OrderedTransaction(int[] items, int[] positions, long[] utils) {

    static OrderedTransaction of(Transaction t, Omega omega) {
        int n = t.size();
        long[] byPosition = new long[n]; // position in the high half, index into t in the low half
        for (int i = 0; i < n; i++) {
            byPosition[i] = ((long) omega.position(t.getItems()[i]) << 32) | i;
        }
        Arrays.sort(byPosition);

        int[] items = new int[n];
        int[] positions = new int[n];
        long[] utils = new long[n];
        for (int k = 0; k < n; k++) {
            int i = (int) byPosition[k];
            items[k] = t.getItems()[i];
            positions[k] = (int) (byPosition[k] >>> 32);
            utils[k] = t.getItemUtils()[i];
        }
        return new OrderedTransaction(items, positions, utils);
    }

    static List<OrderedTransaction> allOf(List<Transaction> transactions, Omega omega) {
        List<OrderedTransaction> ordered = new ArrayList<>(transactions.size());
        for (Transaction t : transactions) {
            ordered.add(of(t, omega));
        }
        return ordered;
    }
}
