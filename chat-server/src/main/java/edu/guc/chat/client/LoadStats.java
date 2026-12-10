package edu.guc.chat.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Simple numbers about a list of times in milliseconds (used by the load test). */
public final class LoadStats {

    private LoadStats() {
    }

    public static double average(List<Long> values) {
        if (values.isEmpty()) return 0;
        double sum = 0;
        for (long v : values) sum += v;
        return sum / values.size();
    }

    public static long max(List<Long> values) {
        return values.isEmpty() ? 0 : Collections.max(values);
    }

    public static long median(List<Long> values) {
        return percentile(values, 50);
    }

    /** Nearest-rank percentile: the smallest value that is at least p percent of all the values. */
    public static long percentile(List<Long> values, int p) {
        if (values.isEmpty()) return 0;
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int rank = (int) Math.ceil(p / 100.0 * sorted.size());
        return sorted.get(Math.min(sorted.size(), Math.max(1, rank)) - 1);
    }
}
