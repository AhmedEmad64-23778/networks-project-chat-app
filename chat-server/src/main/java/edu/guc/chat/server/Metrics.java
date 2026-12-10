package edu.guc.chat.server;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Part 7: live counters of the WebSocket server.
 * Counts received and delivered messages and the time from sending a message to a phone
 * until that phone acks it, and builds the status line printed every 5 seconds.
 * Counters are AtomicLong because many connection threads update them at the same time.
 */
public class Metrics {
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong totalDeliveryMs = new AtomicLong();

    // Only the metrics thread uses these two: the values at the previous report, for the per-second rate.
    private long lastReceived = 0;
    private long lastTime = System.currentTimeMillis();

    /** Called for every new (non-duplicate) message. */
    public void messageReceived() {
        received.incrementAndGet();
    }

    /** Called when a recipient acks a message; ms = time from sending it to that phone until the ack. */
    public void messageDelivered(long ms) {
        delivered.incrementAndGet();
        totalDeliveryMs.addAndGet(ms);
    }

    /**
     * Builds one status line. online and waiting come from the server.
     * Messages per second = new messages since the last report / time since the last report.
     */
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