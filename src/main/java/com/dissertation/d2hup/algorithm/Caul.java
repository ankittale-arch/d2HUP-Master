package com.dissertation.d2hup.algorithm;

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
}
