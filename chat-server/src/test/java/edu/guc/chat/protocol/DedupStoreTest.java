package edu.guc.chat.protocol;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DedupStoreTest {
    private long now = 0;
    private final DedupStore store = new DedupStore(1000, () -> now);

    @Test
    public void secondTimeIsADuplicate() {
        assertTrue(store.firstTime("a"));
        assertFalse(store.firstTime("a"));
        assertTrue(store.firstTime("b"));
    }

    @Test
    public void oldIdsExpire() {
        store.firstTime("a");
        now = 1000;
        assertFalse(store.firstTime("a"));
        now = 1001;
        assertTrue(store.firstTime("a"));
    }
}
