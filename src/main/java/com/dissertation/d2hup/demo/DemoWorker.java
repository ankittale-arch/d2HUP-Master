package com.dissertation.d2hup.demo;

import com.dissertation.d2hup.algorithm.BruteForceHUIMiner;
import com.dissertation.d2hup.algorithm.CaulD2HupMiner;
import com.dissertation.d2hup.algorithm.D2HupMiner;
import com.dissertation.d2hup.algorithm.D2HupParallel;
import com.dissertation.d2hup.algorithm.Omega;
import com.dissertation.d2hup.bench.DatasetStats;
import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs one demo job: reads an SPMF dataset, mines it with the paper's two implementations
 * (plain transaction lists, and CAUL) and with the parallel extension, and emits one JSON
 * object per step. {@link DemoServer} starts this in its own process, because the miners
 * cannot be interrupted and a low threshold can run for hours or exhaust the heap.
 */
public final class DemoWorker {

    private static final int MAX_ROUNDS = 3;
    private static final int WARMUP_TRANSACTIONS = 3_000;
    private static final int WARMUP_MILLIS = 1_000;
    /** Large databases are timed with a single run, so there the warm-up has to do all the work. */
    private static final int WARMUP_MILLIS_LARGE = 4_000;
    private static final int MAX_TRACE_ROWS = 400;
    private static final int MAX_TRACED_NODES = 5_000;
    private static final int PATTERNS_SHOWN = 100;
    private static final int TASKS_SHOWN = 8;
    private static final long RECHECK_BUDGET_NANOS = 5_000_000_000L;
    private static final long BRUTE_FORCE_BUDGET = 1L << 25;

    /** @param threshold absolute utility, or a percentage of total utility if {@code percent} */
    record Settings(double threshold, boolean percent, int threads, boolean orderByItemId) {
    }

    private record Timed<R>(R result, double totalMs, int runs) {
    }

    private record Phased<R>(R result, double orderMs) {
    }

    private DemoWorker() {
    }

    /** Arguments: threshold, "percent" or "absolute", threads, "id" or "bound". The dataset is read from stdin. */
    public static void main(String[] args) throws IOException {
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        Consumer<Map<String, Object>> sink = event -> out.println(Json.write(event));
        Settings settings = new Settings(Double.parseDouble(args[0]), args[1].equals("percent"),
                Integer.parseInt(args[2]), args[3].equals("id"));
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            run(SPMFParser.parse(in), settings, sink);
        } catch (IllegalArgumentException | IllegalStateException e) {
            sink.accept(Json.object("type", "error", "message", rootMessage(e)));
        }
    }

    static void run(List<Transaction> database, Settings settings, Consumer<Map<String, Object>> sink) {
        if (database.isEmpty()) {
            throw new IllegalArgumentException("The dataset is empty.");
        }
        DatasetStats.Stats stats = DatasetStats.compute(database);
        // The miners only use item utilities, so the threshold must not depend on the declared totals.
        long totalUtility = 0L;
        int mismatched = 0;
        for (Transaction t : database) {
            long sum = Arrays.stream(t.getItemUtils()).sum();
            totalUtility += sum;
            if (sum != t.getTransactionUtility()) {
                mismatched++;
            }
        }
        long minUtility = Math.max(1L, Math.round(settings.percent()
                ? totalUtility * settings.threshold() / 100.0 : settings.threshold()));
        sink.accept(Json.object("type", "dataset", "transactions", stats.numTransactions(),
                "items", stats.numDistinctItems(), "avgLength", stats.avgTransactionLength(),
                "maxLength", stats.maxTransactionLength(), "totalUtility", totalUtility,
                "minUtility", minUtility, "mismatched", mismatched));

        int threads = settings.threads();
        status(sink, "Warming up");
        warmUp(database, minUtility, settings);

        status(sink, "Running the paper's method with CAUL");
        Timed<Phased<CaulD2HupMiner.Result>> caulRun = time(() -> caul(database, minUtility, settings));
        CaulD2HupMiner.Result caul = caulRun.result().result();
        Map<String, Object> caulEvent = engine("caul", caulRun, caul.hupSet().size(), caul.nodesVisited());
        addPhases(caulEvent, caulRun.result().orderMs(), caul.setupMillis(), caul.searchMillis());
        sink.accept(caulEvent);

        status(sink, "Running the parallel extension on " + threads + (threads == 1 ? " thread" : " threads"));
        Timed<Phased<D2HupParallel.Result>> parallelRun = time(() -> parallel(database, minUtility, settings));
        D2HupParallel.Result parallel = parallelRun.result().result();
        Map<String, Object> parallelEvent =
                engine("parallel", parallelRun, parallel.hupSet().size(), parallel.nodesVisited());
        addPhases(parallelEvent, parallelRun.result().orderMs(), parallel.setupMillis(), parallel.searchMillis());
        parallelEvent.put("tasks", describeTasks(parallel.perTaskStats()));
        sink.accept(parallelEvent);

        status(sink, "Running the paper's method with plain transaction lists");
        Timed<Phased<D2HupMiner.Result>> plainRun = time(() -> plain(database, minUtility, settings));
        D2HupMiner.Result plain = plainRun.result().result();
        sink.accept(engine("plain", plainRun, plain.hupSet().size(), plain.nodesVisited()));

        status(sink, "Checking the results");
        Boolean bruteForceAgrees = null;
        int items = stats.numDistinctItems();
        if (items <= 15 && database.size() * (1L << items) <= BRUTE_FORCE_BUDGET) {
            bruteForceAgrees = BruteForceHUIMiner.mine(database, minUtility).equals(caul.hupSet());
        }
        sink.accept(Json.object("type", "check",
                "parallelAgrees", parallel.hupSet().equals(caul.hupSet()),
                "plainAgrees", plain.hupSet().equals(caul.hupSet()),
                "bruteForceAgrees", bruteForceAgrees));

        if (caul.nodesVisited() <= MAX_TRACED_NODES && items <= 200) {
            sink.accept(trace(database, minUtility, settings));
        }
        sink.accept(patterns(database, minUtility, caul.hupSet()));
        sink.accept(Json.object("type", "done"));
    }

    // ------------------------------------------------------------------
    // The three implementations. Each includes the cost of computing Omega.
    // ------------------------------------------------------------------

    private static Phased<CaulD2HupMiner.Result> caul(List<Transaction> db, long minUtility, Settings settings) {
        long start = System.nanoTime();
        Omega omega = order(db, settings);
        double orderMs = millisSince(start);
        return new Phased<>(CaulD2HupMiner.mine(db, minUtility, omega, MAX_ROUNDS), orderMs);
    }

    private static Phased<D2HupParallel.Result> parallel(List<Transaction> db, long minUtility, Settings settings) {
        long start = System.nanoTime();
        Omega omega = order(db, settings);
        double orderMs = millisSince(start);
        return new Phased<>(D2HupParallel.mine(db, minUtility, omega, MAX_ROUNDS, settings.threads()), orderMs);
    }

    private static Phased<D2HupMiner.Result> plain(List<Transaction> db, long minUtility, Settings settings) {
        long start = System.nanoTime();
        Omega omega = order(db, settings);
        double orderMs = millisSince(start);
        return new Phased<>(D2HupMiner.mine(db, minUtility, omega, D2HupMiner.Config.full(MAX_ROUNDS)), orderMs);
    }

    private static Omega order(List<Transaction> db, Settings settings) {
        return settings.orderByItemId()
                ? Omega.explicit(db.stream().flatMapToInt(t -> Arrays.stream(t.getItems())).distinct().sorted().toArray())
                : Omega.computeDescendingUBfpe(db);
    }

    /**
     * Runs all three engines in turn so that none is timed on cold code: otherwise whichever runs
     * first looks slowest. A large database is represented by its first transactions at the same
     * absolute threshold, which is always cheaper because utilities only shrink on a subset.
     */
    private static void warmUp(List<Transaction> db, long minUtility, Settings settings) {
        List<Transaction> sample = db.subList(0, Math.min(WARMUP_TRANSACTIONS, db.size()));
        List<Runnable> engines = List.of(
                () -> caul(sample, minUtility, settings),
                () -> parallel(sample, minUtility, settings),
                () -> plain(sample, minUtility, settings));
        int budget = db.size() > WARMUP_TRANSACTIONS ? WARMUP_MILLIS_LARGE : WARMUP_MILLIS;
        long start = System.nanoTime();
        for (int i = 0; millisSince(start) < budget; i++) {
            engines.get(i % engines.size()).run();
        }
    }

    /** Reports the median of several runs, or the single run if it was slow. */
    private static <R> Timed<R> time(Supplier<R> work) {
        List<Timed<R>> timed = new ArrayList<>();
        int runs = 1;
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            R result = work.get();
            double ms = millisSince(start);
            if (i == 0) {
                runs = ms < 20 ? 15 : ms < 1_000 ? 3 : 1;
            }
            timed.add(new Timed<>(result, ms, runs));
        }
        timed.sort(Comparator.comparingDouble(Timed::totalMs));
        return timed.get(runs / 2);
    }

    // ------------------------------------------------------------------
    // Event building.
    // ------------------------------------------------------------------

    private static Map<String, Object> engine(String id, Timed<?> timed, int hups, int nodes) {
        return Json.object("type", "engine", "id", id, "totalMs", timed.totalMs(), "runs", timed.runs(),
                "hups", hups, "nodes", nodes);
    }

    private static void addPhases(Map<String, Object> event, double orderMs, long buildMs, long searchMs) {
        event.put("orderMs", orderMs);
        event.put("buildMs", buildMs);
        event.put("searchMs", searchMs);
    }

    private static Map<String, Object> describeTasks(List<D2HupParallel.TaskStats> tasks) {
        List<D2HupParallel.TaskStats> sorted = new ArrayList<>(tasks);
        sorted.sort(Comparator.comparingInt(D2HupParallel.TaskStats::nodesVisited).reversed());
        List<Object> largest = new ArrayList<>();
        for (D2HupParallel.TaskStats t : sorted.subList(0, Math.min(TASKS_SHOWN, sorted.size()))) {
            largest.add(Json.object("pattern", List.copyOf(t.pattern()), "nodes", t.nodesVisited(), "hups", t.hupSet().size(),
                    "ms", t.wallMillis()));
        }
        return Json.object("count", tasks.size(),
                "handedOff", tasks.stream().filter(t -> t.pattern().size() > 1).count(),
                "nodes", tasks.stream().mapToLong(D2HupParallel.TaskStats::nodesVisited).sum(),
                "largest", largest);
    }

    private static final Pattern RECURSE =
            Pattern.compile("-> RECURSE into (\\[.*]) \\(uBfpe=(\\d+) u=(\\d+) s=(\\d+)\\)");
    private static final Pattern PRUNED = Pattern.compile("-> PRUNED \\(Theorem 1: uBfpe\\((\\[.*])\\)=(\\d+) <");
    private static final Pattern SHORTCUT = Pattern.compile(" W=(\\[.*]) -> (CLOSURE|SINGLETON) ");

    /**
     * Re-runs CAUL with its trace enabled and turns the trace into tree rows in visiting order:
     * one per visited node (with how it was resolved, if a shortcut applied) and one per pruned child.
     */
    static Map<String, Object> trace(List<Transaction> db, long minUtility, Settings settings) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> root = Json.object("depth", 0, "kind", "visit", "pattern", List.of());
        rows.add(root);
        int[] total = {1};
        // Closure and Singleton lines always describe the node visited most recently.
        List<Map<String, Object>> current = new ArrayList<>(List.of(root));
        CaulD2HupMiner.mine(db, minUtility, order(db, settings), MAX_ROUNDS, line -> {
            Map<String, Object> row = null;
            Matcher m = RECURSE.matcher(line);
            if (m.find()) {
                List<Integer> pattern = items(m.group(1));
                long utility = Long.parseLong(m.group(3));
                row = Json.object("depth", pattern.size(), "kind", "visit", "pattern", pattern,
                        "bound", Long.parseLong(m.group(2)), "utility", utility,
                        "support", Long.parseLong(m.group(4)), "hup", utility >= minUtility);
                current.set(0, row);
            } else if ((m = PRUNED.matcher(line)).find()) {
                List<Integer> pattern = items(m.group(1));
                row = Json.object("depth", pattern.size(), "kind", "pruned", "pattern", pattern,
                        "bound", Long.parseLong(m.group(2)));
            } else if ((m = SHORTCUT.matcher(line)).find()) {
                current.get(0).put("shortcut", m.group(2).toLowerCase());
                current.get(0).put("with", items(m.group(1)));
            }
            if (row != null) {
                total[0]++;
                if (rows.size() < MAX_TRACE_ROWS) {
                    rows.add(row);
                }
            }
        });
        return Json.object("type", "trace", "rows", rows, "total", total[0]);
    }

    private static List<Integer> items(String bracketed) {
        return Arrays.stream(bracketed.substring(1, bracketed.length() - 1).split(", "))
                .map(Integer::valueOf).toList();
    }

    /** Recomputes pattern utilities directly from the transactions, independently of any miner. */
    private static Map<String, Object> patterns(List<Transaction> db, long minUtility, Set<Set<Integer>> hups) {
        Map<Integer, List<Transaction>> containing = new HashMap<>();
        for (Transaction t : db) {
            for (int item : t.getItems()) {
                containing.computeIfAbsent(item, k -> new ArrayList<>()).add(t);
            }
        }
        record Scored(Set<Integer> pattern, long utility, int support) {
        }
        List<Scored> scored = new ArrayList<>();
        Map<Integer, Integer> lengths = new TreeMap<>();
        int belowThreshold = 0;
        long deadline = System.nanoTime() + RECHECK_BUDGET_NANOS;
        for (Set<Integer> hup : hups) {
            lengths.merge(hup.size(), 1, Integer::sum);
            if (System.nanoTime() - deadline > 0) {
                continue;
            }
            List<Transaction> candidates = hup.stream().map(containing::get)
                    .min(Comparator.comparingInt(List::size)).orElseThrow();
            long utility = 0L;
            int support = 0;
            for (Transaction t : candidates) {
                long inTransaction = 0L;
                boolean containsAll = true;
                for (int item : hup) {
                    if (!t.contains(item)) {
                        containsAll = false;
                        break;
                    }
                    inTransaction += t.utilityOf(item);
                }
                if (containsAll) {
                    utility += inTransaction;
                    support++;
                }
            }
            if (utility < minUtility) {
                belowThreshold++;
            }
            scored.add(new Scored(hup, utility, support));
        }
        scored.sort(Comparator.comparingLong(Scored::utility).reversed());
        List<Object> top = new ArrayList<>();
        for (Scored s : scored.subList(0, Math.min(PATTERNS_SHOWN, scored.size()))) {
            top.add(Json.object("pattern", s.pattern().stream().sorted().toList(),
                    "utility", s.utility(), "support", s.support()));
        }
        List<Object> histogram = new ArrayList<>();
        lengths.forEach((length, count) -> histogram.add(Json.object("length", length, "count", count)));
        return Json.object("type", "patterns", "total", hups.size(), "rechecked", scored.size(),
                "belowThreshold", belowThreshold, "top", top, "lengths", histogram);
    }

    private static void status(Consumer<Map<String, Object>> sink, String text) {
        sink.accept(Json.object("type", "status", "text", text));
    }

    private static double millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1e6;
    }

    /** ForkJoinPool rethrows task failures wrapped in a copy of themselves; show the original text. */
    private static String rootMessage(Throwable e) {
        while (e.getCause() != null) {
            e = e.getCause();
        }
        return e.getMessage();
    }
}
