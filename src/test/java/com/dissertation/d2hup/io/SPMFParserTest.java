package com.dissertation.d2hup.io;

import com.dissertation.d2hup.model.Transaction;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SPMFParserTest {

    private static final Path DATA_FILE = Path.of("data/foodmart_utility.txt");

    @Test
    void rejectsNegativeItemUtility() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> SPMFParser.parseLine("1 2 3:6:1 -2 3", 1));
        assertTrue(ex.getMessage().contains("negative item utility"),
                "expected a non-negativity error, got: " + ex.getMessage());
    }

    @Test
    void parsesFoodmartDatasetWithoutErrors() throws IOException {
        List<Transaction> transactions = SPMFParser.parse(DATA_FILE);

        assertEquals(58381, transactions.size(), "expected 58381 transactions loaded");

        for (int i = 0; i < transactions.size(); i++) {
            Transaction t = transactions.get(i);
            long sum = 0L;
            for (long u : t.getItemUtils()) {
                sum += u;
            }
            assertEquals(t.getTransactionUtility(), sum,
                    "itemUtils do not sum to transactionUtility on transaction #" + (i + 1)
                            + ": " + t);
        }
    }
}
