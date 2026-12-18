package com.dissertation.d2hup.algorithm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * T Scaul(pat(N)): a Chain of Accurate Utility Lists representing the
 * transaction set of a reverse set enumeration tree node N (Section 6.1).
 */
final class Caul {

    /** summary[j] = (s[j], u[j], uBitem[j], uBfpe[j]) for a relevant item j. */
    record SummaryEntry(long s, long u, long uBitem, long uBfpe) {
    }

    /** All utility lists in T S(pat(N)), i.e. one per transaction. */
    final List<CaulUtilityList> allTransactions;

    /** link[j]: the utility lists (transactions) containing item j. */
    final Map<Integer, List<CaulUtilityList>> link;

    /** The summary table, one entry per item relevant in growing prefix extensions of pat(N). */
    final Map<Integer, SummaryEntry> summary;

    Caul(List<CaulUtilityList> allTransactions, Map<Integer, List<CaulUtilityList>> link,
         Map<Integer, SummaryEntry> summary) {
        this.allTransactions = allTransactions;
        this.link = link;
        this.summary = summary;
    }

    int support() {
        return allTransactions.size();
    }

    /**
     * The scan at the heart of Algorithm 2: computes every item's summary over the given utility
     * lists in one pass per transaction, then keeps the items that are relevant (Corollary 2:
     * uBitem >= minUtility). Cost is proportional to the number of items in the transactions'
     * prefixes, not to the number of items in the database.
     */
    static Caul build(List<CaulUtilityList> transactions, long minUtility) {
        Map<Integer, Accumulator> perItem = accumulate(transactions);
        Map<Integer, List<CaulUtilityList>> link = new HashMap<>();
        Map<Integer, SummaryEntry> summary = new HashMap<>();
        perItem.forEach((item, acc) -> {
            if (acc.uBitem >= minUtility) {
                link.put(item, acc.link);
                summary.put(item, acc.toEntry());
            }
        });
        return new Caul(transactions, link, summary);
    }

    /** The summary of every item that occurs in the database, for the empty pattern. */
    static Map<Integer, SummaryEntry> summarizeRoot(List<OrderedTransaction> transactions) {
        Map<Integer, SummaryEntry> summary = new HashMap<>();
        accumulate(rootLists(transactions)).forEach((item, acc) -> summary.put(item, acc.toEntry()));
        return summary;
    }

    /** Utility lists for the empty pattern: no utility yet, and every item can still extend it. */
    static List<CaulUtilityList> rootLists(List<OrderedTransaction> transactions) {
        List<CaulUtilityList> lists = new ArrayList<>(transactions.size());
        for (OrderedTransaction t : transactions) {
            lists.add(new CaulUtilityList(t, 0L, t.items().length));
        }
        return lists;
    }

    private static Map<Integer, Accumulator> accumulate(List<CaulUtilityList> transactions) {
        Map<Integer, Accumulator> perItem = new HashMap<>();
        Accumulator[] inTransaction = new Accumulator[16];
        for (CaulUtilityList list : transactions) {
            int length = list.prefixLength;
            if (length > inTransaction.length) {
                inTransaction = new Accumulator[Math.max(length, 2 * inTransaction.length)];
            }
            int[] items = list.transaction.items();
            long[] utils = list.transaction.utils();
            long sigma = list.patternUtility;
            for (int k = 0; k < length; k++) {
                Accumulator acc = perItem.computeIfAbsent(items[k], j -> new Accumulator());
                inTransaction[k] = acc;
                sigma += utils[k];
                acc.u += list.patternUtility + utils[k];
                acc.uBfpe += sigma; // the pattern, this item, and everything before it
                acc.link.add(list);
            }
            // Only now is sigma the utility of the transaction's whole prefix extension.
            for (int k = 0; k < length; k++) {
                inTransaction[k].uBitem += sigma;
            }
        }
        return perItem;
    }

    private static final class Accumulator {
        private long u;
        private long uBitem;
        private long uBfpe;
        private final List<CaulUtilityList> link = new ArrayList<>();

        SummaryEntry toEntry() {
            return new SummaryEntry(link.size(), u, uBitem, uBfpe);
        }
    }
}
