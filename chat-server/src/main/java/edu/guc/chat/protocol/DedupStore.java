package edu.guc.chat.protocol;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Remembers the ids of received messages for a limited time. One object shared by all connections. */
public class DedupStore {
    private final Map<String, Long> seen = new LinkedHashMap<>(); // id -> time, oldest first
    private final long keepMillis;
    private final LongSupplier clock;

    public DedupStore(long keepMillis) {
        this(keepMillis, System::currentTimeMillis);
    }

    /** Tests pass their own clock so they don't have to wait. */
    DedupStore(long keepMillis, LongSupplier clock) {
        this.keepMillis = keepMillis;
        this.clock = clock;
    }

    /** True the first time an id is seen, false for a duplicate. Synchronized: many client threads call it. */
    public synchronized boolean firstTime(String id) {
        long now = clock.getAsLong();
        removeOlderThan(now - keepMillis);
        return seen.putIfAbsent(id, now) == null;
    }

    /** Used when saving a message failed, so the phone's retry is not mistaken for a duplicate. */
    public synchronized void forget(String id) {
        seen.remove(id);
    }

    private void removeOlderThan(long limit) {
        Iterator<Long> times = seen.values().iterator();
        while (times.hasNext() && times.next() < limit) times.remove();
    }
}
