package edu.guc.chat.client;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

import edu.guc.chat.client.LoadStats;

public class LoadStatsTest {

    private static final List<Long> ONE_TO_TEN = List.of(10L, 1L, 9L, 2L, 8L, 3L, 7L, 4L, 6L, 5L); // not sorted on purpose

    @Test
    public void averageMedianAndMax() {
        assertEquals(5.5, LoadStats.average(ONE_TO_TEN), 0.0001);
        assertEquals(5, LoadStats.median(ONE_TO_TEN));
        assertEquals(10, LoadStats.max(ONE_TO_TEN));
    }

    @Test
    public void percentileUsesTheNearestRank() {
        assertEquals(9, LoadStats.percentile(ONE_TO_TEN, 90));
        assertEquals(10, LoadStats.percentile(ONE_TO_TEN, 95)); // 95% of 10 values: rank 10
        assertEquals(1, LoadStats.percentile(ONE_TO_TEN, 1));
        assertEquals(10, LoadStats.percentile(ONE_TO_TEN, 100));
    }

    @Test
    public void oneValueIsEveryPercentile() {
        assertEquals(7, LoadStats.percentile(List.of(7L), 95));
        assertEquals(7, LoadStats.median(List.of(7L)));
    }

    @Test
    public void emptyListGivesZeroInsteadOfCrashing() {
        assertEquals(0.0, LoadStats.average(List.of()), 0.0);
        assertEquals(0, LoadStats.percentile(List.of(), 95));
        assertEquals(0, LoadStats.max(List.of()));
    }

    @Test
    public void theInputListIsNotChanged() {
        List<Long> input = new java.util.ArrayList<>(List.of(3L, 1L, 2L));
        LoadStats.percentile(input, 50);
        assertEquals(List.of(3L, 1L, 2L), input);
    }
}
