package com.dissertation.d2hup.bench;

import com.dissertation.d2hup.algorithm.CaulD2HupMiner;
import com.dissertation.d2hup.algorithm.TwoPhaseTwuMiner;
import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Sequential performance benchmark of d2HUP (CAUL / Part 5) against a naive
 * TWU two-phase baseline, on the full foodmart dataset, at several minU
 * thresholds expressed as a percentage of total database utility (paper
 * Section 7 / Table 3 convention). Establishes the sequential numbers a
 * later parallel implementation will be compared against.
 *
 * Not a gamma/phi ablation (that is a later step) and not multi-threaded.
 */
public final class BenchmarkRunner {

    private static final int MAX_ROUNDS = 3;
    private static final long TWU_DEADLINE_MILLIS = 90_000;
    private static final int TWU_MAX_CANDIDATES_PER_LEVEL = 300_000;
    /** Runs take tens of milliseconds, so a fixed small number of them would be timed on cold JVM code. */
    private static final int WARMUP_MILLIS = 2_000;
    private static final int TIMED_RUNS = 7;

    /** level1OrRootSurvivors: TWU's level-1 TWU-surviving item count, or d2HUP's root relevant-item count. */
    private record AlgoResult(int numHups, int maxPatternLength, long nodesOrCandidates,
                               long setupMillis, long searchMillis, int level1OrRootSurvivors) {
    }

    private record TimedRun(long timeMs, long peakMemoryMb, AlgoResult result) {
    }

    private record RunOutcome(String status, long timeMs, long peakMemoryMb, int numHups,
                               int maxPatternLength, long nodesOrCandidates,
                               long setupMillis, long searchMillis, int level1OrRootSurvivors) {
        static RunOutcome ok(TimedRun median) {
            AlgoResult r = median.result();
            return new RunOutcome("ok", median.timeMs(), median.peakMemoryMb(),
                    r.numHups(), r.maxPatternLength(), r.nodesOrCandidates(),
                    r.setupMillis(), r.searchMillis(), r.level1OrRootSurvivors());
        }

        static RunOutcome failed(String status, long timeMs) {
            return new RunOutcome(status, timeMs, -1, -1, -1, -1, -1, -1, -1);
        }
    }

    @FunctionalInterface
    private interface AlgoRun {
        AlgoResult run();
    }

    public static void main(String[] args) throws IOException {
        Path dataFile = Path.of("data/foodmart_utility.txt");
        System.out.println("Loading " + dataFile + " ...");
        List<Transaction> transactions = SPMFParser.parse(dataFile);
        DatasetStats.Stats stats = DatasetStats.compute(transactions);
        System.out.println("transactions=" + stats.numTransactions()
                + " distinctItems=" + stats.numDistinctItems()
                + " totalDatabaseUtility=" + stats.totalDatabaseUtility());

        // Spans "very few HUPs" to "explosively many" for this dataset (see exploration
        // in-session: 0.5% finds none, 0.1%-0.015% grow steadily, 0.01% explodes to ~229K).
        // Matches the paper's own Table 3(f) Foodmart range (0.1% down to 0.01%), plus one
        // higher anchor point (0.5%) where the naive TWU baseline still completes.
        //
        // NOTE (investigated after an earlier run looked suspicious): the minimum TWU across
        // ALL 1559 items in this dataset is 265,662 - strictly above every one of 0.1%..0.01%
        // (176,455 down to 17,645). So TWU's level-1 filter genuinely keeps all 1559 items at
        // every one of those thresholds (verified independently, not a bug) and only starts
        // discriminating at/above roughly 0.15% (minU ~ 265,662). See level1_or_root_survivors
        // in the output: it will read 1559 for every TWU row here except 0.5%.
        double[] minUPercents = {0.5, 0.1, 0.05, 0.02, 0.015, 0.01};

        Path outFile = Path.of("bench_results.csv");
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(outFile))) {
            csv.println("algorithm,minU_percent,minU_absolute,time_ms,setup_ms,search_ms,peak_memory_mb,"
                    + "num_hups,max_pattern_length,nodes_or_candidates,level1_or_root_survivors,status");
            csv.flush();

            for (double percent : minUPercents) {
                long minU = Math.round(stats.totalDatabaseUtility() * (percent / 100.0));
                System.out.println("=== minU_percent=" + percent + "%  minU_absolute=" + minU + " ===");

                RunOutcome d2hup = benchmark(() -> runD2Hup(transactions, minU));
                writeRow(csv, "d2HUP", percent, minU, d2hup);
                System.out.println("  d2HUP:        " + d2hup);

                RunOutcome twu = benchmark(() -> runTwu(transactions, minU));
                writeRow(csv, "TWU-TwoPhase", percent, minU, twu);
                System.out.println("  TWU-TwoPhase: " + twu);
            }
        }
        System.out.println("Wrote " + outFile.toAbsolutePath());
    }

    // ------------------------------------------------------------------
    // Timing harness: discarded warmup runs, then 7 timed runs, report the median one.
    // ------------------------------------------------------------------

    private static RunOutcome benchmark(AlgoRun algoRun) {
        List<TimedRun> timed = new ArrayList<>();

        long benchmarkStart = System.currentTimeMillis();
        for (int i = 0; timed.size() < TIMED_RUNS; i++) {
            boolean warmUp = i == 0
                    || (timed.isEmpty() && System.currentTimeMillis() - benchmarkStart < WARMUP_MILLIS);
            System.gc();
            MemorySampler sampler = new MemorySampler();
            sampler.start();
            long start = System.currentTimeMillis();
            AlgoResult result;
            try {
                result = algoRun.run();
            } catch (OutOfMemoryError oom) {
                sampler.stop();
                return RunOutcome.failed("oom", System.currentTimeMillis() - start);
            } catch (RuntimeException e) {
                sampler.stop();
                return RunOutcome.failed("aborted: " + e.getMessage(), System.currentTimeMillis() - start);
            }
            long elapsed = System.currentTimeMillis() - start;
            long peakMb = sampler.stop();

            if (warmUp) {
                continue;
            }
            timed.add(new TimedRun(elapsed, peakMb, result));
        }

        return RunOutcome.ok(medianByTime(timed));
    }

    private static TimedRun medianByTime(List<TimedRun> runs) {
        List<TimedRun> sorted = new ArrayList<>(runs);
        sorted.sort((a, b) -> Long.compare(a.timeMs(), b.timeMs()));
        TimedRun mid = sorted.get(sorted.size() / 2);
        long medianMem = sorted.stream().mapToLong(TimedRun::peakMemoryMb).sorted()
                .toArray()[sorted.size() / 2];
        return new TimedRun(mid.timeMs(), medianMem, mid.result());
    }

    private static AlgoResult runD2Hup(List<Transaction> transactions, long minU) {
        CaulD2HupMiner.Result r = CaulD2HupMiner.mine(transactions, minU, MAX_ROUNDS);
        int maxLen = 0;
        for (Set<Integer> hup : r.hupSet()) {
            maxLen = Math.max(maxLen, hup.size());
        }
        return new AlgoResult(r.hupSet().size(), maxLen, r.nodesVisited(),
                r.setupMillis(), r.searchMillis(), r.rootRelevantCount());
    }

    private static AlgoResult runTwu(List<Transaction> transactions, long minU) {
        TwoPhaseTwuMiner.Result r = TwoPhaseTwuMiner.mine(
                transactions, minU, TWU_DEADLINE_MILLIS, TWU_MAX_CANDIDATES_PER_LEVEL);
        return new AlgoResult(r.hupSet().size(), r.maxPatternLength(), r.candidatesGenerated(),
                r.setupMillis(), r.searchMillis(), r.level1SurvivorCount());
    }

    private static void writeRow(PrintWriter csv, String algorithm, double percent, long minU, RunOutcome o) {
        csv.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s%n",
                algorithm, percent, minU, o.timeMs(), o.setupMillis(), o.searchMillis(), o.peakMemoryMb(),
                o.numHups(), o.maxPatternLength(), o.nodesOrCandidates(), o.level1OrRootSurvivors(),
                quoteIfNeeded(o.status()));
        csv.flush();
    }

    private static String quoteIfNeeded(String status) {
        return status.contains(",") ? "\"" + status.replace("\"", "\"\"") + "\"" : status;
    }

    /** Samples heap usage (totalMemory - freeMemory) on a fixed interval to approximate peak usage during a run. */
    private static final class MemorySampler {
        private volatile boolean running = true;
        private volatile long peakBytes = 0L;
        private Thread thread;

        void start() {
            Runtime rt = Runtime.getRuntime();
            thread = new Thread(() -> {
                while (running) {
                    long used = rt.totalMemory() - rt.freeMemory();
                    if (used > peakBytes) {
                        peakBytes = used;
                    }
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        long stop() {
            running = false;
            try {
                thread.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return peakBytes / (1024 * 1024);
        }
    }

    private BenchmarkRunner() {
    }
}
