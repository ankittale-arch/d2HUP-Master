package com.dissertation.d2hup.algorithm;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.dissertation.d2hup.algorithm.Table1Fixture.A;
import static com.dissertation.d2hup.algorithm.Table1Fixture.B;
import static com.dissertation.d2hup.algorithm.Table1Fixture.C;
import static com.dissertation.d2hup.algorithm.Table1Fixture.D;
import static com.dissertation.d2hup.algorithm.Table1Fixture.DATABASE;
import static com.dissertation.d2hup.algorithm.Table1Fixture.EXPECTED_HUP_SET;
import static com.dissertation.d2hup.algorithm.Table1Fixture.MIN_UTILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Validates BruteForceHUIMiner against the paper's own worked example:
 * Liu, Wang, Fung, "Mining High Utility Patterns in One Phase without
 * Generating Candidates," IEEE TKDE 2015, Table 1 and Section 2.
 * See {@link Table1Fixture} for the transaction data and its derivation.
 */
class BruteForceHUIMinerTest {

    @Test
    void reproducesPapersWorkedExampleHupSet() {
        Set<Set<Integer>> actual = BruteForceHUIMiner.mine(DATABASE, MIN_UTILITY);

        assertEquals(EXPECTED_HUP_SET, actual);
    }

    @Test
    void sanityCheckMatchesPapersOwnUtilityValues() {
        assertEquals(27L, BruteForceHUIMiner.utilityOf(Set.of(A, B), DATABASE));
        assertEquals(28L, BruteForceHUIMiner.utilityOf(Set.of(A, C), DATABASE));
        assertEquals(24L, BruteForceHUIMiner.utilityOf(Set.of(B, C), DATABASE));
        assertEquals(31L, BruteForceHUIMiner.utilityOf(Set.of(A, B, C), DATABASE));
        assertEquals(13L, BruteForceHUIMiner.utilityOf(Set.of(A, B, C, D), DATABASE));
    }
}
