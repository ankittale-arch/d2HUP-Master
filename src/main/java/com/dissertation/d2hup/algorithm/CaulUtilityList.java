package com.dissertation.d2hup.algorithm;

/**
 * One transaction's utility-list entry within a CAUL node (Section 6.1).
 * Immutable per reverse set enumeration tree level: the underlying
 * transaction (its item/utility arrays) is never copied or modified, only
 * referenced, so pseudo projection (Algorithm 2) shares that memory across
 * every node whose pattern the transaction supports. Only the two small
 * per-level values are fresh at each level.
 */
final class CaulUtilityList {

    final OrderedTransaction transaction;
    /** u(pat(N), transaction): the current pattern's utility in this transaction. */
    final long patternUtility;
    /** How many of the transaction's items come before pat(N) in Omega: only these can still extend it. */
    final int prefixLength;

    CaulUtilityList(OrderedTransaction transaction, long patternUtility, int prefixLength) {
        this.transaction = transaction;
        this.patternUtility = patternUtility;
        this.prefixLength = prefixLength;
    }
}
