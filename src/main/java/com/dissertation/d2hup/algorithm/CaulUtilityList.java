package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

/**
 * One transaction's utility-list entry within a CAUL node (Section 6.1).
 * Immutable per reverse set enumeration tree level: the underlying
 * Transaction (its item/utility arrays) is never copied or modified, only
 * referenced, so pseudo projection (Algorithm 2) shares that memory across
 * every node whose pattern the transaction supports. Only the small
 * per-level patternUtility value is fresh at each level.
 */
final class CaulUtilityList {

    final Transaction transaction;
    /** u(pat(N), transaction): the current pattern's utility in this transaction. */
    final long patternUtility;

    CaulUtilityList(Transaction transaction, long patternUtility) {
        this.transaction = transaction;
        this.patternUtility = patternUtility;
    }
}
