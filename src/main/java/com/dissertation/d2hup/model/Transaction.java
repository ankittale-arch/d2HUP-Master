package com.dissertation.d2hup.model;

import java.util.Arrays;

/**
 * A single transaction (basket) from a utility-mining dataset.
 * {@code items} and {@code itemUtils} are parallel arrays: itemUtils[i] is the
 * utility of items[i] in this transaction. items must be sorted ascending.
 */
public final class Transaction {

    private final int[] items;
    private final long[] itemUtils;
    private final long transactionUtility;

    public Transaction(int[] items, long[] itemUtils, long transactionUtility) {
        if (items.length != itemUtils.length) {
            throw new IllegalArgumentException(
                    "items and itemUtils must have the same length: "
                            + items.length + " vs " + itemUtils.length);
        }
        this.items = items;
        this.itemUtils = itemUtils;
        this.transactionUtility = transactionUtility;
    }

    public int[] getItems() {
        return items;
    }

    public long[] getItemUtils() {
        return itemUtils;
    }

    public long getTransactionUtility() {
        return transactionUtility;
    }

    public int size() {
        return items.length;
    }

    /**
     * Returns the utility of the given item in this transaction, or -1 if the
     * item is not present. items must be sorted ascending for this to work.
     */
    public long utilityOf(int item) {
        int idx = Arrays.binarySearch(items, item);
        return idx >= 0 ? itemUtils[idx] : -1L;
    }

    public boolean contains(int item) {
        return Arrays.binarySearch(items, item) >= 0;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(items[i]);
        }
        sb.append(':').append(transactionUtility).append(':');
        for (int i = 0; i < itemUtils.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(itemUtils[i]);
        }
        return sb.toString();
    }
}
