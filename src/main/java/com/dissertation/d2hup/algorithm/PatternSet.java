package com.dissertation.d2hup.algorithm;

import java.util.AbstractSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The patterns found by a run, in the order they were added. Behaves exactly like a
 * {@code LinkedHashSet<Set<Integer>>}, which is unusably slow for this: the hash code of a
 * {@code Set<Integer>} is the sum of its elements, so on foodmart at 0.01% the 229,240 patterns
 * have only 10,176 different hash codes. This class hashes patterns by a sum of scrambled items,
 * and computes it once per pattern, so that combining the sets of parallel tasks is cheap.
 *
 * Patterns must not be modified after being added.
 */
final class PatternSet extends AbstractSet<Set<Integer>> {

    private record Entry(Set<?> pattern, int hash) {
        static Entry of(Set<?> pattern) {
            int hash = 0;
            for (Object item : pattern) {
                hash += scramble(item.hashCode()); // a sum, so that iteration order does not matter
            }
            return new Entry(pattern, hash);
        }

        /** The finalizer of MurmurHash3: spreads small differences in x over all bits. */
        private static int scramble(int x) {
            x ^= x >>> 16;
            x *= 0x85ebca6b;
            x ^= x >>> 13;
            x *= 0xc2b2ae35;
            return x ^ x >>> 16;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Entry other && hash == other.hash && pattern.equals(other.pattern);
        }
    }

    private final Set<Entry> entries = new LinkedHashSet<>();

    @Override
    public boolean add(Set<Integer> pattern) {
        return entries.add(Entry.of(pattern));
    }

    /** Like {@link #addAll}, but reuses the hashes that are already known. */
    void addAllFrom(PatternSet other) {
        entries.addAll(other.entries);
    }

    @Override
    public boolean contains(Object o) {
        return o instanceof Set<?> pattern && entries.contains(Entry.of(pattern));
    }

    @Override
    public int size() {
        return entries.size();
    }

    @Override
    public Iterator<Set<Integer>> iterator() {
        Iterator<Entry> it = entries.iterator();
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return it.hasNext();
            }

            @Override
            @SuppressWarnings("unchecked") // only add() creates stored entries, and it takes a Set<Integer>
            public Set<Integer> next() {
                return (Set<Integer>) it.next().pattern();
            }

            @Override
            public void remove() {
                it.remove();
            }
        };
    }
}
