package edu.guc.chat.server;

import java.util.concurrent.atomic.AtomicLong;

public class Metrics {
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong totalDeliveryMs = new AtomicLong();

    private long lastReceived = 0;
    private long lastTime = System.currentTimeMillis();

    public void messageReceived() {
        received.incrementAndGet();
    }

    public void messageDelivered(long ms) {
        delivered.incrementAndGet();
        totalDeliveryMs.addAndGet(ms);
    }

    public String report(int online, int waiting) {
        long now = System.currentTimeMillis();
        long r = received.get();
        long d = delivered.get();

        double perSecond = (r - lastReceived) * 1000.0 / Math.max(1, now - lastTime);
        lastReceived = r;
        lastTime = now;

        long avg = (d == 0) ? 0 : totalDeliveryMs.get() / d;

        return String.format("[%tT] online: %d | messages: %d (%.1f/s) | delivered: %d | waiting: %d | avg delivery: %d ms",
                now, online, r, perSecond, d, waiting, avg);
    }
}