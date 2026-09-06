package com.dissertation.d2hup.algorithm;

import com.dissertation.d2hup.model.Transaction;

import java.util.List;
import java.util.Set;

/**
 * The paper's own worked example: Liu, Wang, Fung, "Mining High Utility
 * Patterns in One Phase without Generating Candidates," IEEE TKDE 2015,
 * Table 1 and Section 2.
 *
 * Item -> id mapping: a=1, b=2, c=3, d=4, e=5, f=6, g=7 (i.e. the item ids
 * are already in the paper's illustrative lexicographic Omega order).
 * Prices (external utility), Table 1(b): a=1, b=3, c=5, d=2, e=2, f=1, g=1.
 * Per-item utility in each transaction below is quantity (Table 1(a)) times
 * price, i.e. u(i, t) as defined in Definition 1/3 of the paper - verified
 * by hand against the paper's own worked values u({a,b})=27, u({a,c})=28,
 * u({b,c})=24, u({a,b,c})=31, u({a,b,c,d})=13.
 */
final class Table1Fixture {

    static final int A = 1, B = 2, C = 3, D = 4, E = 5, F = 6, G = 7;

    static final List<Transaction> DATABASE = List.of(
            // t1: a=1, c=1, e=1 -> u(a)=1*1=1, u(c)=1*5=5, u(e)=1*2=2
            new Transaction(new int[]{A, C, E}, new long[]{1, 5, 2}, 8),
            // t2: a=6, b=2, c=2, f=5 -> u(a)=6, u(b)=6, u(c)=10, u(f)=5
            new Transaction(new int[]{A, B, C, F}, new long[]{6, 6, 10, 5}, 27),
            // t3: a=1, b=1, c=1, d=2, e=6, g=5 -> u(a)=1, u(b)=3, u(c)=5, u(d)=4, u(e)=12, u(g)=5
            new Transaction(new int[]{A, B, C, D, E, G}, new long[]{1, 3, 5, 4, 12, 5}, 30),
            // t4: a=3, b=1, d=4, e=3 -> u(a)=3, u(b)=3, u(d)=8, u(e)=6
            new Transaction(new int[]{A, B, D, E}, new long[]{3, 3, 8, 6}, 20),
            // t5: a=2, b=1, d=2, f=2 -> u(a)=2, u(b)=3, u(d)=4, u(f)=2
            new Transaction(new int[]{A, B, D, F}, new long[]{2, 3, 4, 2}, 11)
    );

    static final long MIN_UTILITY = 30L;

    /** Omega exactly as used in the paper's Fig. 1 / Fig. 2 illustrations: lexicographic a,b,c,d,e,f,g. */
    static final Omega LEXICOGRAPHIC_OMEGA = Omega.explicit(A, B, C, D, E, F, G);

    static final Set<Set<Integer>> EXPECTED_HUP_SET = Set.of(
            Set.of(A, B, C),
            Set.of(A, B, D),
            Set.of(A, D, E),
            Set.of(A, B, D, E),
            Set.of(B, D, E),
            Set.of(D, E),
            Set.of(A, B, C, D, E, G)
    );

    private Table1Fixture() {
    }
}
