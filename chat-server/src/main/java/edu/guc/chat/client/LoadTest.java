package edu.guc.chat.client;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import edu.guc.chat.server.WebChatServer;

/**
 * Part 8: load test for the WebSocket server.
 * Starts many simulated users that log in and send messages to each other at the same time,
 * then prints how many messages were acked and delivered, the throughput, and the average,
 * median, p95 and max ack and delivery times, plus one CSV line per run.
 *
 * Usage: LoadTest <users> <messages each> <gap ms> [host]
 * Example: LoadTest 50 20 100 = 50 users, 20 messages each, one every 100 ms.
 * The server must run in plain mode (ws), for example: WebChatServer loadtest.db
 */
public class LoadTest {

    /** Password of every simulated account (load-0, load-1, ...). */
    static final String PASSWORD = "load1234";

    /**
     * One simulated phone. User i sends to user i+1 (the last one to user 0), so every user
     * sends and receives. It times each message: send -> server ack, and sender -> arrival.
     */
    static class LoadUser extends WebSocketClient {
        final String name;
        final String partner;

        /** Message id -> time it was sent, to time the server's ack. */
        final Map<String, Long> sentAt = new ConcurrentHashMap<>();
        final List<Long> ackTimes = Collections.synchronizedList(new ArrayList<>());
        final List<Long> deliveryTimes = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger errors = new AtomicInteger();

        // Login state: the id of the register/login request, the result, and a latch to wait for the answer.
        private volatile String authId;
        private volatile boolean loggedIn = false;
        private volatile CountDownLatch authAnswer;

        LoadUser(URI server, String name, String partner) {
            super(server);
            this.name = name;
            this.partner = partner;
        }

        @Override
        public void onOpen(ServerHandshake handshake) { }

        @Override
        /**
         * Handles everything the server sends: login answers, acks (ack time),
         * messages from the neighbour (delivery time, then an ack back like a real phone) and errors.
         */
        public void onMessage(String text) {
            long now = System.currentTimeMillis();
            JsonObject m = JsonParser.parseString(text).getAsJsonObject();
            String type = m.get("type").getAsString();
            String ackId = m.has("ackId") ? m.get("ackId").getAsString() : null;

            if ((type.equals("register") || type.equals("login")) && ackId != null && ackId.equals(authId)) {
                loggedIn = true;
                authAnswer.countDown();
            } else if (type.equals("error") && ackId != null && ackId.equals(authId)) {
                authAnswer.countDown();
            } else if (type.equals("ack")) {
                Long sent = sentAt.remove(ackId);
                if (sent != null) ackTimes.add(now - sent);
            } else if (type.equals("msg")) {
                deliveryTimes.add(now - m.get("ts").getAsLong());
                JsonObject ack = new JsonObject();
                ack.addProperty("type", "ack");
                ack.addProperty("id", UUID.randomUUID().toString());
                ack.addProperty("from", name);
                ack.addProperty("to", m.get("from").getAsString());
                ack.addProperty("ts", now);
                ack.addProperty("ackId", m.get("id").getAsString());
                send(ack.toString());
            } else if (type.equals("error")) {
                errors.incrementAndGet();
            }
        }

        @Override
        public void onClose(int code, String reason, boolean remote) { }

        @Override
        public void onError(Exception ex) {
            errors.incrementAndGet();
        }

        /** Tries register first, then login (the account may exist from an earlier run). Waits up to 10 s for each. */
        boolean logIn() throws InterruptedException {
            for (String type : new String[] {"register", "login"}) {
                authId = UUID.randomUUID().toString();
                authAnswer = new CountDownLatch(1);
                JsonObject request = new JsonObject();
                request.addProperty("type", type);
                request.addProperty("id", authId);
                request.addProperty("from", name);
                request.addProperty("ts", System.currentTimeMillis());
                request.addProperty("body", PASSWORD);
                send(request.toString());
                authAnswer.await(10, TimeUnit.SECONDS);
                if (loggedIn) return true;
            }
            return false;
        }

        /** Sends count messages to the partner, one every gapMs ms, noting the send time of each. */
        void sendMessages(int count, long gapMs) throws InterruptedException {
            for (int i = 0; i < count; i++) {
                String id = UUID.randomUUID().toString();
                long now = System.currentTimeMillis();
                JsonObject msg = new JsonObject();
                msg.addProperty("type", "msg");
                msg.addProperty("id", id);
                msg.addProperty("from", name);
                msg.addProperty("to", partner);
                msg.addProperty("ts", now);
                msg.addProperty("body", "load test message " + i);
                sentAt.put(id, now);
                send(msg.toString());
                Thread.sleep(gapMs);
            }
        }
    }

    /**
     * Logs all users in (not timed), then starts one thread per user so everyone sends at
     * the same time, waits up to 10 s for the last acks and deliveries, and prints the results.
     */
    public static void main(String[] args) throws Exception {
        int users = args.length > 0 ? Integer.parseInt(args[0]) : 50;
        int perUser = args.length > 1 ? Integer.parseInt(args[1]) : 20;
        long gapMs = args.length > 2 ? Long.parseLong(args[2]) : 100;
        String host = args.length > 3 ? args[3] : "localhost";
        URI server = new URI("ws://" + host + ":" + WebChatServer.WS_PORT);

        System.out.println("Load test: " + users + " users, " + perUser + " messages each, one every " + gapMs + " ms");

        List<LoadUser> all = new ArrayList<>();
        for (int i = 0; i < users; i++) {
            LoadUser u = new LoadUser(server, "load-" + i, "load-" + ((i + 1) % users));
            if (!u.connectBlocking(10, TimeUnit.SECONDS) || !u.logIn()) {
                System.out.println("User " + u.name + " could not connect or log in. Stopping.");
                for (LoadUser x : all) x.close();
                u.close();
                return;
            }
            all.add(u);
        }
        System.out.println("All " + users + " users are logged in. Sending...");

        long start = System.currentTimeMillis();
        List<Thread> senders = new ArrayList<>();
        for (LoadUser u : all) {
            Thread t = new Thread(() -> {
                try {
                    u.sendMessages(perUser, gapMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            senders.add(t);
            t.start();
        }
        for (Thread t : senders) t.join();

        int sent = users * perUser;
        long waitUntil = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < waitUntil && (count(all, true) < sent || count(all, false) < sent)) {
            Thread.sleep(100);
        }
        long durationMs = Math.max(1, System.currentTimeMillis() - start);

        List<Long> acks = new ArrayList<>();
        List<Long> deliveries = new ArrayList<>();
        int errors = 0;
        for (LoadUser u : all) {
            synchronized (u.ackTimes) { acks.addAll(u.ackTimes); }
            synchronized (u.deliveryTimes) { deliveries.addAll(u.deliveryTimes); }
            errors += u.errors.get();
        }

        System.out.println();
        System.out.println("users            : " + users);
        System.out.println("messages sent    : " + sent);
        System.out.println("acked by server  : " + acks.size() + "   (lost: " + (sent - acks.size()) + ")");
        System.out.println("delivered        : " + deliveries.size());
        System.out.println("errors           : " + errors);
        System.out.printf("throughput       : %.1f messages/s%n", acks.size() * 1000.0 / durationMs);
        System.out.println("ack time (ms)    : " + stats(acks));
        System.out.println("delivery (ms)    : " + stats(deliveries));
        System.out.println();
        System.out.println("CSV: users,sent,acked,delivered,errors,ack_avg,ack_p95,delivery_avg,delivery_p95");
        System.out.println("CSV: " + users + "," + sent + "," + acks.size() + "," + deliveries.size() + "," + errors
                + "," + avg(acks) + "," + percentile(acks, 95) + "," + avg(deliveries) + "," + percentile(deliveries, 95));

        for (LoadUser u : all) u.closeBlocking();
    }

    /** Acks (true) or deliveries (false) received so far by all users. */
    private static int count(List<LoadUser> all, boolean acks) {
        int total = 0;
        for (LoadUser u : all) total += acks ? u.ackTimes.size() : u.deliveryTimes.size();
        return total;
    }

    /** "avg | median | p95 | max" for a list of times. */
    private static String stats(List<Long> times) {
        if (times.isEmpty()) return "none";
        return "avg " + avg(times) + " | median " + percentile(times, 50) + " | p95 " + percentile(times, 95)
                + " | max " + Collections.max(times);
    }

    /** Average of the times. */
    private static long avg(List<Long> times) {
        if (times.isEmpty()) return 0;
        long sum = 0;
        for (long t : times) sum += t;
        return sum / times.size();
    }

    /** The time that p% of the messages were at or below (p = 50 gives the median). */
    private static long percentile(List<Long> times, int p) {
        if (times.isEmpty()) return 0;
        List<Long> sorted = new ArrayList<>(times);
        Collections.sort(sorted);
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, index));
    }
}