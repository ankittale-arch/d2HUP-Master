package com.dissertation.d2hup.demo;

import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DemoWorkerTest {

    /** The paper's Table 1, a=1 ... g=7. */
    private static final String TABLE_1 = """
            1 3 5:8:1 5 2
            1 2 3 6:27:6 6 10 5
            1 2 3 4 5 7:30:1 3 5 4 12 5
            1 2 4 5:20:3 3 8 6
            1 2 4 6:11:2 3 4 2
            """;

    private static final DemoWorker.Settings PAPER_ORDER = new DemoWorker.Settings(30, false, 2, true);

    @Test
    void allEnginesAgreeOnTable1() throws IOException {
        List<Map<String, Object>> events = new ArrayList<>();
        DemoWorker.run(table1(), PAPER_ORDER, events::add);

        List<Map<String, Object>> engines = events.stream().filter(e -> e.get("type").equals("engine")).toList();
        assertEquals(List.of("caul", "parallel", "plain"), engines.stream().map(e -> e.get("id")).toList());
        for (Map<String, Object> engine : engines) {
            assertEquals(7, engine.get("hups"));
            assertEquals(8, engine.get("nodes"));
        }
        Map<String, Object> check = event(events, "check");
        assertEquals(true, check.get("parallelAgrees"));
        assertEquals(true, check.get("plainAgrees"));
        assertEquals(true, check.get("bruteForceAgrees"));
        assertEquals(0, event(events, "patterns").get("belowThreshold"));
        assertEquals("done", events.getLast().get("type"));
    }

    /** Guards the parsing of CaulD2HupMiner's trace text: a wording change there must not silently empty the tree. */
    @Test
    void traceContainsEveryVisitedNodeAndItsShortcut() throws IOException {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows =
                (List<Map<String, Object>>) DemoWorker.trace(table1(), 30, PAPER_ORDER).get("rows");

        List<Object> visited = rows.stream().filter(r -> r.get("kind").equals("visit"))
                .map(r -> r.get("pattern")).toList();
        // Same nodes as D2HupMinerTest's part 4: 0, 4, 6, 8, 16, 24, 32, 64.
        assertEquals(List.of(List.of(), List.of(3), List.of(3, 2), List.of(4), List.of(5), List.of(5, 4),
                List.of(6), List.of(7)), visited);
        assertEquals("singleton", row(rows, List.of(4)).get("shortcut"));
        assertEquals("closure", row(rows, List.of(5, 4)).get("shortcut"));
    }

    @Test
    void rejectsBadSettings() {
        Map<String, String> good = Map.of("threshold", "0.1", "unit", "percent", "threads", "4");
        assertEquals(List.of("0.1", "percent", "4", "bound"), DemoServer.workerArguments(good));
        for (Map<String, String> bad : List.of(
                Map.of("threshold", "", "threads", "4"),
                Map.of("threshold", "0", "threads", "4"),
                Map.of("threshold", "NaN", "threads", "4"),
                Map.of("threshold", "101", "unit", "percent", "threads", "4"),
                Map.of("threshold", "5", "threads", "0"))) {
            assertThrows(IllegalArgumentException.class, () -> DemoServer.workerArguments(bad), bad.toString());
        }
    }

    private static Map<String, Object> event(List<Map<String, Object>> events, String type) {
        return events.stream().filter(e -> e.get("type").equals(type)).findFirst().orElseThrow();
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, List<Integer> pattern) {
        return rows.stream().filter(r -> r.get("pattern").equals(pattern) && r.get("kind").equals("visit"))
                .findFirst().orElseThrow();
    }

    private static List<Transaction> table1() throws IOException {
        return SPMFParser.parse(new BufferedReader(new StringReader(TABLE_1)));
    }
}
