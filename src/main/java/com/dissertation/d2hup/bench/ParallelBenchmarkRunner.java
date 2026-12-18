package com.dissertation.d2hup.bench;

import com.dissertation.d2hup.algorithm.CaulD2HupMiner;
import com.dissertation.d2hup.algorithm.D2HupParallel;
import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ForkJoinPool;

/**
 * Speedup benchmark: D2HupParallel at several ForkJoinPool sizes against the
 * CaulD2HupMiner sequential baseline, at the same minU thresholds used in
 * BenchmarkRunner (bench_results.csv), for direct comparability. Both the
 * sequential baseline and every parallel configuration are measured in this
 * same run (not reused from an earlier process) so timings are taken under
 * consistent conditions.
 *
 * Pool size 1 is included deliberately: comparing sequential vs.
 * parallel-at-pool-1 isolates the fixed cost of the parallel decomposition
 * itself (task creation, ForkJoinPool overhead) from the benefit of actual
 * concurrency (pool size >= 2), which speedup-at-pool-N alone cannot show.
 */
public final class ParallelBenchmarkRunner {

    private static final int MAX_ROUNDS = 3;
    /** Runs take tens of milliseconds, so a fixed small number of them would be timed on cold JVM code. */
    private static final int WARMUP_MILLIS = 2_000;
    private static final int TIMED_RUNS = 7;
    private static final int[] POOL_SIZES = {1, 2, 4, 8, 10};

    private record RunStats(long timeMs, long setupMs, long searchMs, long peakMemoryMb,
                             int numHups, int nodesVisited, int rootRelevantCount) {
    }

    public static void main(String[] args) throws IOException {
        Path dataFile = Path.of("data/foodmart_utility.txt");
        System.out.println("Loading " + dataFile + " ...");
        List<Transaction> transactions = SPMFParser.parse(dataFile);
        DatasetStats.Stats stats = DatasetStats.compute(transactions);
        System.out.println("transactions=" + stats.numTransactions()
                + " distinctItems=" + stats.numDistinctItems()
                + " totalDatabaseUtility=" + stats.totalDatabaseUtility()
                + " availableProcessors=" + Runtime.getRuntime().availableProcessors());

        double[] minUPercents = {0.5, 0.1, 0.05, 0.02, 0.015, 0.01};

        Path outFile = Path.of("parallel_bench_results.csv");
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(outFile))) {
            csv.println("algorithm,minU_percent,minU_absolute,pool_size,time_ms,setup_ms,search_ms,"
                    + "speedup,peak_memory_mb,num_hups,nodes_visited,root_relevant_count");
            csv.flush();

            for (double percent : minUPercents) {
                long minU = Math.round(stats.totalDatabaseUtility() * (percent / 100.0));
                System.out.println("=== minU_percent=" + percent + "%  minU_absolute=" + minU + " ===");

                RunStats seq = benchmarkSequential(transactions, minU);
                writeRow(csv, "sequential", percent, minU, 1, seq, 1.0);
                System.out.println("  sequential:        " + seq);

                for (int poolSize : POOL_SIZES) {
                    RunStats par = benchmarkParallel(transactions, minU, poolSize);
                    double speedup = (double) seq.timeMs() / (double) par.timeMs();
                    writeRow(csv, "parallel", percent, minU, poolSize, par, speedup);
                    System.out.printf("  parallel pool=%-2d  %s  speedup=%.2fx%n", poolSize, par, speedup);
                }
            }
        }
        System.out.println("Wrote " + outFile.toAbsolutePath());
    }

    private static RunStats benchmarkSequential(List<Transaction> transactions, long minU) {
        List<RunStats> timed = new ArrayList<>();
        long benchmarkStart = System.currentTimeMillis();
        for (int i = 0; timed.size() < TIMED_RUNS; i++) {
            boolean warmUp = i == 0
                    || (timed.isEmpty() && System.currentTimeMillis() - benchmarkStart < WARMUP_MILLIS);
            System.gc();
            MemorySampler sampler = new MemorySampler();
            sampler.start();
            long start = System.currentTimeMillis();
            CaulD2HupMiner.Result r = CaulD2HupMiner.mine(transactions, minU, MAX_ROUNDS);
            long elapsed = System.currentTimeMillis() - start;
            long peakMb = sampler.stop();
            if (warmUp) {
                continue;
            }
            timed.add(new RunStats(elapsed, r.setupMillis(), r.searchMillis(), peakMb,
                    r.hupSet().size(), r.nodesVisited(), r.rootRelevantCount()));
        }
        return medianByTime(timed);
    }

    private static RunStats benchmarkParallel(List<Transaction> transactions, long minU, int poolSize) {
        List<RunStats> timed = new ArrayList<>();
        long benchmarkStart = System.currentTimeMillis();
        for (int i = 0; timed.size() < TIMED_RUNS; i++) {
            boolean warmUp = i == 0
                    || (timed.isEmpty() && System.currentTimeMillis() - benchmarkStart < WARMUP_MILLIS);
            System.gc();
            MemorySampler sampler = new MemorySampler();
            sampler.start();
            ForkJoinPool pool = new ForkJoinPool(poolSize);
            long elapsed;
            D2HupParallel.Result r;
            try {
                long start = System.currentTimeMillis();
                r = D2HupParallel.mine(transactions, minU, MAX_ROUNDS, pool);
                elapsed = System.currentTimeMillis() - start;
            } finally {
                // shutdown() alone does NOT block for worker-thread termination; without
                // awaitTermination, the next iteration's new pool can start while this one's
                // threads are still winding down, causing thread oversubscription that
                // produced wildly inconsistent timings (e.g. a 29s outlier between two <7s
                // runs) in an earlier version of this benchmark.
                pool.shutdown();
                try {
                    if (!pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
                        System.err.println("WARNING: pool (size=" + poolSize + ") did not terminate within 30s");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            long peakMb = sampler.stop();
            if (warmUp) {
                continue;
            }
            timed.add(new RunStats(elapsed, r.setupMillis(), r.searchMillis(), peakMb,
                    r.hupSet().size(), r.nodesVisited(), r.rootRelevantCount()));
        }
        return medianByTime(timed);
    }

    private static RunStats medianByTime(List<RunStats> runs) {
        List<RunStats> sorted = new ArrayList<>(runs);
        sorted.sort((a, b) -> Long.compare(a.timeMs(), b.timeMs()));
        return sorted.get(sorted.size() / 2);
    }

    private static void writeRow(PrintWriter csv, String algorithm, double percent, long minU,
                                  int poolSize, RunStats s, double speedup) {
        csv.printf("%s,%s,%d,%d,%d,%d,%d,%.3f,%d,%d,%d,%d%n",
                algorithm, percent, minU, poolSize, s.timeMs(), s.setupMs(), s.searchMs(),
                speedup, s.peakMemoryMb(), s.numHups(), s.nodesVisited(), s.rootRelevantCount());
        csv.flush();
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

    private ParallelBenchmarkRunner() {
    }
}
