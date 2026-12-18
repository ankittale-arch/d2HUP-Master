package com.dissertation.d2hup.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local web demo comparing the paper's d2HUP with the parallel extension on a dataset of your
 * choice. Start it with {@code ./demo.sh [port]}. Only reachable from this computer.
 *
 * Each job runs in a separate {@link DemoWorker} process whose output lines are streamed to the
 * page as they appear. There is at most one job: starting another replaces it.
 */
public final class DemoServer {

    private static final int DEFAULT_PORT = 8080;
    private static final int TIME_LIMIT_SECONDS = 120;
    private static final int MAX_THREADS = 64;
    private static final Path FOODMART = Path.of("data/foodmart_utility.txt");

    private final AtomicReference<Process> current = new AtomicReference<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "demo-time-limit");
        t.setDaemon(true);
        return t;
    });

    private DemoServer() {
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        DemoServer demo = new DemoServer();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", demo::servePage);
        server.createContext("/api/run", demo::run);
        server.createContext("/api/cancel", demo::cancel);
        Runtime.getRuntime().addShutdownHook(new Thread(demo::stopCurrent));
        server.start();
        System.out.println("d2HUP demo: http://localhost:" + server.getAddress().getPort() + "  (Ctrl+C to stop)");
    }

    private void servePage(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestURI().getPath().equals("/")) {
            respond(exchange, 404, "Not found");
            return;
        }
        try (InputStream page = DemoServer.class.getResourceAsStream("/demo/index.html")) {
            String html = new String(page.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("{{THREADS}}", String.valueOf(Runtime.getRuntime().availableProcessors()));
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            respond(exchange, 200, html);
        }
    }

    private void cancel(HttpExchange exchange) throws IOException {
        if (isFromPage(exchange)) {
            stopCurrent();
            respond(exchange, 200, "ok");
        }
    }

    private void run(HttpExchange exchange) throws IOException {
        if (!isFromPage(exchange)) {
            return;
        }
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        List<String> workerArgs;
        try {
            workerArgs = workerArguments(query);
        } catch (IllegalArgumentException e) {
            exchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
            respond(exchange, 400, e.getMessage());
            return;
        }

        Process worker = startWorker(workerArgs);
        Process previous = current.getAndSet(worker);
        if (previous != null) {
            previous.destroyForcibly();
        }
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> limit = timer.schedule(() -> {
            timedOut.set(true);
            worker.destroyForcibly();
        }, TIME_LIMIT_SECONDS, TimeUnit.SECONDS);

        try {
            boolean foodmart = "foodmart".equals(query.get("sample"));
            try (InputStream dataset = foodmart ? Files.newInputStream(FOODMART) : exchange.getRequestBody()) {
                sendDataset(dataset, worker);
            }
            exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody();
                 BufferedReader lines = new BufferedReader(
                         new InputStreamReader(worker.getInputStream(), StandardCharsets.UTF_8))) {
                streamEvents(lines, out, worker, timedOut);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            limit.cancel(false);
            worker.destroyForcibly(); // also covers the browser going away mid-run
            current.compareAndSet(worker, null);
            exchange.close();
        }
    }

    /** The worker stops reading at the first malformed line; the rest of the upload must still be consumed. */
    private static void sendDataset(InputStream dataset, Process worker) throws IOException {
        try (OutputStream stdin = worker.getOutputStream()) {
            byte[] buffer = new byte[1 << 16];
            int n;
            while ((n = dataset.read(buffer)) > 0) {
                try {
                    stdin.write(buffer, 0, n);
                } catch (IOException workerStoppedReading) {
                    dataset.transferTo(OutputStream.nullOutputStream());
                    return;
                }
            }
        } catch (IOException e) {
            if (worker.isAlive()) {
                throw e;
            }
        }
    }

    private static void streamEvents(BufferedReader lines, OutputStream out, Process worker, AtomicBoolean timedOut)
            throws IOException, InterruptedException {
        boolean finished = false;
        try {
            String line;
            while ((line = lines.readLine()) != null) {
                if (!line.startsWith("{")) {
                    continue; // the JVM itself prints here when it runs out of memory
                }
                finished = line.startsWith("{\"type\":\"done\"") || line.startsWith("{\"type\":\"error\"");
                writeLine(out, line);
            }
        } catch (IOException e) {
            if (worker.isAlive()) {
                throw e;
            }
        }
        if (!finished) {
            int exitCode = worker.waitFor();
            String reason;
            if (timedOut.get()) {
                reason = "Stopped after " + TIME_LIMIT_SECONDS + " seconds. Try a higher minimum utility.";
            } else if (exitCode == 3) { // -XX:+ExitOnOutOfMemoryError
                reason = "Ran out of memory. Try a higher minimum utility.";
            } else {
                reason = "Stopped.";
            }
            writeLine(out, Json.write(Json.object("type", "error", "message", reason)));
        }
    }

    private static void writeLine(OutputStream out, String line) throws IOException {
        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static Process startWorker(List<String> workerArgs) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:MaxRAMPercentage=40", "-XX:+ExitOnOutOfMemoryError",
                "-cp", System.getProperty("java.class.path"), DemoWorker.class.getName()));
        command.addAll(workerArgs);
        return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    static List<String> workerArguments(Map<String, String> query) {
        double threshold;
        int threads;
        try {
            threshold = Double.parseDouble(query.getOrDefault("threshold", ""));
            threads = Integer.parseInt(query.getOrDefault("threads", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Minimum utility and threads must be numbers.");
        }
        boolean percent = "percent".equals(query.get("unit"));
        if (!(threshold > 0) || Double.isInfinite(threshold) || (percent && threshold > 100)) {
            throw new IllegalArgumentException("Minimum utility must be above 0"
                    + (percent ? " and at most 100%." : "."));
        }
        if (threads < 1 || threads > MAX_THREADS) {
            throw new IllegalArgumentException("Threads must be between 1 and " + MAX_THREADS + ".");
        }
        return List.of(String.valueOf(threshold), percent ? "percent" : "absolute", String.valueOf(threads),
                "id".equals(query.get("order")) ? "id" : "bound");
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> query = new HashMap<>();
        for (String pair : raw == null ? new String[0] : raw.split("&")) {
            String[] parts = pair.split("=", 2);
            query.put(parts[0], parts.length < 2 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return query;
    }

    /** Other websites cannot send this header to localhost, so they cannot start jobs here. */
    private static boolean isFromPage(HttpExchange exchange) throws IOException {
        if (exchange.getRequestMethod().equals("POST") && exchange.getRequestHeaders().containsKey("X-D2hup-Demo")) {
            return true;
        }
        respond(exchange, 403, "Use the demo page.");
        return false;
    }

    private void stopCurrent() {
        Process worker = current.getAndSet(null);
        if (worker != null) {
            worker.destroyForcibly();
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
