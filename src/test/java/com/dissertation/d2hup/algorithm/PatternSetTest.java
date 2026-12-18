package com.dissertation.d2hup.algorithm;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PatternSetTest {

    @Test
    void behavesLikeAnOrdinarySetOfSets() {
        PatternSet patterns = new PatternSet();
        assertTrue(patterns.add(new LinkedHashSet<>(List.of(3, 1))));
        assertTrue(patterns.add(Set.of(4))); // same hash code as {1, 3} in java.util
        assertFalse(patterns.add(new LinkedHashSet<>(List.of(1, 3))), "item order must not matter");

        Set<Set<Integer>> ordinary = new HashSet<>(Set.of(Set.of(1, 3), Set.of(4)));
        assertEquals(ordinary, patterns);
        assertEquals(patterns, ordinary);
        assertEquals(ordinary.hashCode(), patterns.hashCode());
        assertTrue(patterns.contains(Set.of(1, 3)));
        assertFalse(patterns.contains(Set.of(1, 4)));
        assertFalse(patterns.contains("not a pattern"));
    }

    @Test
    void addAllFromKeepsEachPatternOnce() {
        PatternSet first = new PatternSet();
        first.add(Set.of(1));
        first.add(Set.of(1, 2));
        PatternSet second = new PatternSet();
        second.add(Set.of(2, 1));
        second.add(Set.of(3));
        first.addAllFrom(second);
        assertEquals(Set.of(Set.of(1), Set.of(1, 2), Set.of(3)), first);
    }
}
