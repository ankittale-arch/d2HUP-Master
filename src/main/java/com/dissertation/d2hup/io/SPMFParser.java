package com.dissertation.d2hup.io;

import com.dissertation.d2hup.model.Transaction;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses utility-mining transaction files in the SPMF format:
 * {@code item1 item2 item3:transactionUtility:util1 util2 util3}
 * e.g. {@code 190 250 357 367 600 1426:7701:1496 1295 720 1396 924 1870}
 * Items within a line are expected to already be sorted ascending, as is
 * standard for this format.
 */
public final class SPMFParser {

    private SPMFParser() {
    }

    public static List<Transaction> parse(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file)) {
            return parse(reader);
        }
    }

    /** Parses until end of input. Does not close the reader. */
    public static List<Transaction> parse(BufferedReader reader) throws IOException {
        List<Transaction> transactions = new ArrayList<>();
        String line;
        int lineNo = 0;
        while ((line = reader.readLine()) != null) {
            lineNo++;
            if (line.isBlank()) {
                continue;
            }
            transactions.add(parseLine(line, lineNo));
        }
        return transactions;
    }

    static Transaction parseLine(String line, int lineNo) {
        String[] parts = line.split(":");
        if (parts.length != 3) {
            throw new IllegalArgumentException(
                    "Line " + lineNo + ": expected 3 ':'-separated fields, got " + parts.length
                            + ": \"" + line + "\"");
        }

        String[] itemTokens = parts[0].trim().split("\\s+");
        String[] utilTokens = parts[2].trim().split("\\s+");
        long transactionUtility;
        try {
            transactionUtility = Long.parseLong(parts[1].trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "Line " + lineNo + ": invalid transaction utility \"" + parts[1] + "\"", e);
        }

        if (itemTokens.length != utilTokens.length) {
            throw new IllegalArgumentException(
                    "Line " + lineNo + ": item count (" + itemTokens.length
                            + ") does not match utility count (" + utilTokens.length + ")");
        }

        int n = itemTokens.length;
        int[] items = new int[n];
        long[] itemUtils = new long[n];
        for (int i = 0; i < n; i++) {
            try {
                items[i] = Integer.parseInt(itemTokens[i]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "Line " + lineNo + ": invalid item id \"" + itemTokens[i] + "\"", e);
            }
            try {
                itemUtils[i] = Long.parseLong(utilTokens[i]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "Line " + lineNo + ": invalid item utility \"" + utilTokens[i] + "\"", e);
            }
            if (itemUtils[i] < 0) {
                throw new IllegalArgumentException(
                        "Line " + lineNo + ": negative item utility \"" + utilTokens[i]
                                + "\" violates Definition 1's non-negativity assumption (u(i,t) >= 0)");
            }
            if (i > 0 && items[i] <= items[i - 1]) {
                throw new IllegalArgumentException(
                        "Line " + lineNo + ": items not strictly ascending at index " + i
                                + " (" + items[i - 1] + " -> " + items[i] + ")");
            }
        }

        return new Transaction(items, itemUtils, transactionUtility);
    }
}
