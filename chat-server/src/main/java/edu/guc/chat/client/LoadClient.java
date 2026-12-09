package edu.guc.chat.client;

import edu.guc.chat.protocol.CodecException;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.MessageCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One simulated phone for the load test. It logs in, sends numbered messages to its partner,
 * acks every message it receives (like a real phone) and records what happened.
 *
 * It works with any protocol, because it only talks through a MessageCodec. It does not know
 * about WebSockets: it writes to a FrameSink, so unit tests can plug it straight into the server code.
 */
public class LoadClient {

    /** Where the client writes its frames: a real WebSocket, or a test double. */
    public interface FrameSink {
        void send(String frame);
    }

    public static final String PASSWORD = "load1234";

    private final String name;
    private final String partner;
    private final MessageCodec codec;
    private final String runTag;
    private final FrameSink out;

    private final Map<String, Long> sentAt = new ConcurrentHashMap<>();            // message id -> send time
    private final List<Long> ackTimes = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> deliveryTimes = Collections.synchronizedList(new ArrayList<>());
    private final Set<String> received = ConcurrentHashMap.newKeySet();            // ids of messages received
    private final AtomicInteger sent = new AtomicInteger();
    private final AtomicInteger duplicates = new AtomicInteger();
    private final AtomicInteger errors = new AtomicInteger();
    private volatile long lastEventAt;

    private volatile String authId = "";
    private volatile boolean loggedIn;
    private volatile CountDownLatch authAnswer = new CountDownLatch(0);

    /**
     * @param runTag text at the start of every message body of this run. Messages without it (left over from an
     *               earlier run) are acked but not counted.
     */
    public LoadClient(String name, String partner, MessageCodec codec, String runTag, FrameSink out) {
        this.name = name;
        this.partner = partner;
        this.codec = codec;
        this.runTag = runTag;
        this.out = out;
    }

    public String name() {
        return name;
    }

    // ---------- Logging in ----------

    /** Logs in; if the account does not exist yet, registers it. Returns true when the server accepted us. */
    public boolean logIn(long timeoutMs) throws InterruptedException {
        return auth(Message.LOGIN, timeoutMs) || auth(Message.REGISTER, timeoutMs);
    }

    private boolean auth(String type, long timeoutMs) throws InterruptedException {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        authId = id;
        authAnswer = new CountDownLatch(1);
        Message request = type.equals(Message.LOGIN)
                ? Message.login(id, name, now, PASSWORD)
                : Message.register(id, name, now, PASSWORD);
        out.send(codec.encode(request));
        authAnswer.await(timeoutMs, TimeUnit.MILLISECONDS);
        return loggedIn;
    }

    // ---------- Sending ----------

    /** Sends count messages to the partner, one every gapMs. Each body is at least sizeBytes long. */
    public void sendMessages(int count, long gapMs, int sizeBytes) throws InterruptedException {
        for (int i = 0; i < count; i++) {
            String id = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            sentAt.put(id, now);
            sent.incrementAndGet();
            out.send(codec.encode(Message.msg(id, name, partner, now, body(i, sizeBytes))));
            if (gapMs > 0 && i < count - 1) Thread.sleep(gapMs);
        }
    }

    /** runTag + sender + number, padded with 'x' up to sizeBytes (plain ASCII, so characters = bytes). */
    String body(int number, int sizeBytes) {
        StringBuilder sb = new StringBuilder(runTag).append(name).append('#').append(number).append(' ');
        while (sb.length() < sizeBytes) sb.append('x');
        return sb.toString();
    }

    // ---------- Receiving ----------

    /** Call this for every frame that arrives from the server. */
    public void onFrame(String frame) {
        long now = System.currentTimeMillis();
        Message m;
        try {
            m = codec.decode(frame);
        } catch (CodecException e) {
            errors.incrementAndGet();
            return;
        }
        switch (m.type()) {
            case Message.LOGIN, Message.REGISTER -> {
                if (m.ackId().equals(authId)) {
                    loggedIn = true;
                    authAnswer.countDown();
                }
            }
            case Message.ERROR -> {
                if (!m.ackId().isEmpty() && m.ackId().equals(authId)) authAnswer.countDown();
                else errors.incrementAndGet();
            }
            case Message.ACK -> {
                Long start = sentAt.remove(m.ackId());   // the server confirms one of our messages
                if (start != null) {
                    ackTimes.add(now - start);
                    lastEventAt = now;
                }
            }
            case Message.MSG -> onDelivery(m, now);
            default -> { }
        }
    }

    private void onDelivery(Message m, long now) {
        // A real phone acks every message it receives, so we do too.
        out.send(codec.encode(Message.receiverAck(UUID.randomUUID().toString(), name, m.from(), now, m.id())));
        if (!m.body().startsWith(runTag)) return;   // left over from an earlier run
        if (received.add(m.id())) {
            deliveryTimes.add(now - m.ts());        // sender and receiver run in the same program: same clock
            lastEventAt = now;
        } else {
            duplicates.incrementAndGet();           // the same message id arrived again
        }
    }

    /** Called by the socket when sending a frame failed. */
    public void countError() {
        errors.incrementAndGet();
    }

    // ---------- Results ----------

    public int sent() {
        return sent.get();
    }

    public int acked() {
        return ackTimes.size();
    }

    /** Different messages received (a repeat does not count twice). */
    public int delivered() {
        return received.size();
    }

    public int duplicates() {
        return duplicates.get();
    }

    public int errors() {
        return errors.get();
    }

    public long lastEventAt() {
        return lastEventAt;
    }

    /** Time from sending a message until the server's ack arrived, in ms. */
    public List<Long> ackTimes() {
        synchronized (ackTimes) {
            return new ArrayList<>(ackTimes);
        }
    }

    /** Time from sending a message until it arrived at the partner, in ms. */
    public List<Long> deliveryTimes() {
        synchronized (deliveryTimes) {
            return new ArrayList<>(deliveryTimes);
        }
    }
}
