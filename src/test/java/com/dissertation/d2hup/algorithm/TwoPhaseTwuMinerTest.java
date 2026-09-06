package com.dissertation.d2hup.algorithm;

import org.junit.jupiter.api.Test;

import static com.dissertation.d2hup.algorithm.Table1Fixture.DATABASE;
import static com.dissertation.d2hup.algorithm.Table1Fixture.EXPECTED_HUP_SET;
import static com.dissertation.d2hup.algorithm.Table1Fixture.MIN_UTILITY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TwoPhaseTwuMinerTest {

    @Test
    void reproducesPapersWorkedExampleHupSet() {
        TwoPhaseTwuMiner.Result result = TwoPhaseTwuMiner.mine(DATABASE, MIN_UTILITY);

        assertEquals(EXPECTED_HUP_SET, result.hupSet());
        assertEquals(6, result.maxPatternLength());
        System.out.println("[TWU baseline / Table1] candidatesGenerated=" + result.candidatesGenerated());
        // The baseline must generate at least as many candidates as d2HUP's 8 visited nodes,
        // since it explores by TWU (a much looser bound) rather than the tight uBfpe/Closure/Singleton machinery.
        assertTrue(result.candidatesGenerated() >= 8);
    }
}
