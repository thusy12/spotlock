package dev.spotlock.ai.model;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import dev.spotlock.ai.application.port.out.PredictionPort.Features;

public final class SyntheticHistory {
    private SyntheticHistory() {}

    public static List<BookingHistory> training() {
        return generate(41001, 4000);
    }

    static List<BookingHistory> generate(long seed, int size) {
        var random = new Random(seed);
        var rows = new ArrayList<BookingHistory>(size);
        for (int i = 0; i < size; i++) {
            int quantity = 1 + random.nextInt(4);
            int checkout = 10 + random.nextInt(460);
            int leadMinutes = 15 + random.nextInt(28 * 24 * 60);
            var booking = new Features(quantity, Duration.ofSeconds(checkout), Duration.ofMinutes(leadMinutes));
            // Deliberately noisy demo assumptions, not observations about real guests.
            double logOdds = -3.2 + 0.17 * leadMinutes / 1440.0 + 0.004 * checkout - 0.65 * (quantity - 1);
            double probability = 1.0 / (1.0 + StrictMath.exp(-logOdds));
            rows.add(new BookingHistory(booking, random.nextDouble() < probability));
        }
        return List.copyOf(rows);
    }

    public static void exportDemo(PrintStream out) {
        writeCsv(out, generate(41003, 100));
    }

    static void writeCsv(PrintStream out, List<BookingHistory> rows) {
        out.println("quantity,checkout_seconds,lead_seconds,no_show");
        for (var row : rows) {
            var features = row.booking();
            out.println(features.quantity() + "," + features.checkoutTime().toSeconds() + ","
                    + features.leadTime().toSeconds() + "," + row.noShow());
        }
    }
}
