package com.dissertation.d2hup.bench;

import com.dissertation.d2hup.io.SPMFParser;
import com.dissertation.d2hup.model.Transaction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;

/** Basic descriptive statistics of a transaction database, used to pick sensible minU thresholds. */
public final class DatasetStats {

    public record Stats(int numTransactions, int numDistinctItems, double avgTransactionLength,
                         int maxTransactionLength, long totalDatabaseUtility) {
    }

    private DatasetStats() {
    }

    public static Stats compute(List<Transaction> transactions) {
        TreeSet<Integer> distinctItems = new TreeSet<>();
        long totalUtility = 0L;
        long totalLength = 0L;
        int maxLength = 0;
        for (Transaction t : transactions) {
            for (int item : t.getItems()) {
                distinctItems.add(item);
            }
            totalUtility += t.getTransactionUtility();
            int len = t.size();
            totalLength += len;
            maxLength = Math.max(maxLength, len);
        }
        double avgLength = transactions.isEmpty() ? 0.0 : (double) totalLength / transactions.size();
        return new Stats(transactions.size(), distinctItems.size(), avgLength, maxLength, totalUtility);
    }

    public static void main(String[] args) throws IOException {
        Path file = args.length > 0 ? Path.of(args[0]) : Path.of("data/foodmart_utility.txt");
        List<Transaction> transactions = SPMFParser.parse(file);
        Stats stats = compute(transactions);

        System.out.println("Dataset: " + file);
        System.out.println("  transactions            = " + stats.numTransactions());
        System.out.println("  distinct items           = " + stats.numDistinctItems());
        System.out.printf("  avg transaction length   = %.3f%n", stats.avgTransactionLength());
        System.out.println("  max transaction length   = " + stats.maxTransactionLength());
        System.out.println("  total database utility   = " + stats.totalDatabaseUtility());
    }
}
