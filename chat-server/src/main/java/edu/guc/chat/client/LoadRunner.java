package edu.guc.chat.client;

import edu.guc.chat.protocol.JsonCodec;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.MessageCodec;
import edu.guc.chat.protocol.PipeCodec;
import edu.guc.chat.server.WebChatServer;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Load test for the chat server. It starts many simulated phones in ONE program (so they share one clock),
 * each phone sends numbered messages to the next phone in a ring, and the program counts what was lost or
 * repeated and how long messages took. Every run adds one line to a CSV file.
 *
 * Arguments are key=value pairs, all optional (the server must be running):
 *   protocol=json|pipe|both   clients=5,10,20   messages=20   gap=100   size=100
 *   host=localhost   label=near-router   out=load-results.csv
 * A list (clients=5,10,20 or protocol=both) makes one run per combination.
 */
public class LoadRunner {

    static final String USAGE = """
            Arguments (key=value, all optional):
              protocol=json|pipe|both   which protocol the simulated phones speak (default json)
              clients=5,10,20           number of phones; a list makes one run for each (default 5)
              messages=20               messages each phone sends (default 20)
              gap=100                   milliseconds between two messages of one phone (default 100)
              size=100                  message body size in bytes; a list is allowed (default 100)
              host=localhost            server address (default localhost)
              label=text               a note saved in the CSV, e.g. near-router or far-room
              out=load-results.csv      CSV file; each run adds one line (default load-results.csv)""";

    static final String CSV_HEADER = "timestamp,protocol,clients,messages_each,message_bytes,frame_bytes,gap_ms,host,label,"
            + "sent,acked,delivered,lost,duplicates,errors,duration_s,throughput_msg_s,"
            + "ack_avg_ms,ack_median_ms,ack_p95_ms,ack_max_ms,"
            + "delivery_avg_ms,delivery_median_ms,delivery_p95_ms,delivery_max_ms";

    private static final Set<String> KEYS =
            Set.of("protocol", "clients", "messages", "gap", "size", "host", "label", "out");
    private static final long LOGIN_TIMEOUT_MS = 10_000;
    private static final long FINISH_TIMEOUT_MS = 10_000;

    /** The settings of one run. */
    record Setup(String protocol, int clients, int messages, int gapMs, int sizeBytes, String host, String label) {
    }

    /** The numbers of one run. */
    record Result(Setup setup, int frameBytes, int sent, int acked, int delivered, int duplicates, int errors,
                  long durationMs, List<Long> ackTimes, List<Long> deliveryTimes) {
        int lost() {
            return sent - delivered;
        }

        double throughput() {
            return delivered * 1000.0 / durationMs;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options;
        List<String> protocols;
        List<Integer> clientCounts;
        List<Integer> sizes;
        int messages;
        int gap;
        try {
            options = parseOptions(args);
            protocols = protocols(options.getOrDefault("protocol", "json"));
            clientCounts = numbers("clients", options.getOrDefault("clients", "5"), 2);
            sizes = numbers("size", options.getOrDefault("size", "100"), 1);
            messages = numbers("messages", options.getOrDefault("messages", "20"), 1).get(0);
            gap = numbers("gap", options.getOrDefault("gap", "100"), 0).get(0);
        } catch (IllegalArgumentException e) {
            System.out.println(e.getMessage());
            System.out.println();
            System.out.println(USAGE);
            return;
        }
        String host = options.getOrDefault("host", "localhost");
        String label = options.getOrDefault("label", "");
        Path csv = Path.of(options.getOrDefault("out", "load-results.csv"));

        for (int size : sizes) {
            for (int clients : clientCounts) {
                for (String protocol : protocols) {
                    Setup setup = new Setup(protocol, clients, messages, gap, size, host, label);
                    System.out.println();
                    System.out.println("=== " + protocol + ", " + clients + " phones, " + messages + " messages each, "
                            + size + " bytes, one message every " + gap + " ms ===");
                    Result result = run(setup);
                    print(result);
                    appendCsv(csv, result);
                    Thread.sleep(1000);   // let the server settle before the next run
                }
            }
        }
        System.out.println();
        System.out.println("Results added to " + csv.toAbsolutePath());
    }

    // ---------- One run ----------

    static Result run(Setup s) throws Exception {
        MessageCodec codec = s.protocol().equals("pipe") ? new PipeCodec() : new JsonCodec();
        String tag = "r" + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x100000, 0xFFFFFF)) + ":";
        URI server = new URI("ws://" + s.host() + ":" + WebChatServer.WS_PORT);

        List<LoadSocket> sockets = new ArrayList<>();
        try {
            for (int i = 0; i < s.clients(); i++) {
                String name = "load-" + i;
                String partner = "load-" + ((i + 1) % s.clients());   // a ring: everybody sends to the next phone
                LoadSocket socket = new LoadSocket(server, name, partner, codec, tag);
                sockets.add(socket);
                if (!socket.connectBlocking(LOGIN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    throw new IOException(name + " could not connect to " + server + ". Is the server running?");
                }
                if (!socket.user.logIn(LOGIN_TIMEOUT_MS)) {
                    throw new IOException(name + " could not log in or register.");
                }
            }
            System.out.println("All " + s.clients() + " phones are logged in. Sending...");

            // Everybody starts sending at the same moment.
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> senders = new ArrayList<>();
            for (LoadSocket socket : sockets) {
                Thread t = new Thread(() -> {
                    try {
                        go.await();
                        socket.user.sendMessages(s.messages(), s.gapMs(), s.sizeBytes());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }, "sender-" + socket.user.name());
                senders.add(t);
                t.start();
            }
            long start = System.currentTimeMillis();
            go.countDown();
            for (Thread t : senders) t.join();

            // Wait until everything arrived, but not forever: what is still missing is "lost".
            long deadline = System.currentTimeMillis() + FINISH_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline && !finished(sockets, s.messages())) Thread.sleep(50);

            return collect(s, codec, sockets, start);
        } finally {
            for (LoadSocket socket : sockets) {
                try {
                    socket.closeBlocking();
                } catch (Exception ignored) {
                    // closing is best effort
                }
            }
        }
    }

    /** Every phone got all its acks and received all the messages its partner sent. */
    private static boolean finished(List<LoadSocket> sockets, int messages) {
        for (LoadSocket socket : sockets) {
            if (socket.user.acked() < messages || socket.user.delivered() < messages) return false;
        }
        return true;
    }

    private static Result collect(Setup s, MessageCodec codec, List<LoadSocket> sockets, long start) {
        int sent = 0, acked = 0, delivered = 0, duplicates = 0, errors = 0;
        long lastEvent = start;
        List<Long> ackTimes = new ArrayList<>();
        List<Long> deliveryTimes = new ArrayList<>();
        for (LoadSocket socket : sockets) {
            LoadClient u = socket.user;
            sent += u.sent();
            acked += u.acked();
            delivered += u.delivered();
            duplicates += u.duplicates();
            errors += u.errors();
            lastEvent = Math.max(lastEvent, u.lastEventAt());
            ackTimes.addAll(u.ackTimes());
            deliveryTimes.addAll(u.deliveryTimes());
        }
        LoadClient first = sockets.get(0).user;
        String sample = codec.encode(Message.msg("00000000-0000-0000-0000-000000000000", "load-0", "load-1",
                1_700_000_000_000L, first.body(0, s.sizeBytes())));
        int frameBytes = sample.getBytes(StandardCharsets.UTF_8).length;
        return new Result(s, frameBytes, sent, acked, delivered, duplicates, errors,
                Math.max(1, lastEvent - start), ackTimes, deliveryTimes);
    }

    /** One simulated phone: a WebSocket connection around a LoadClient. */
    static class LoadSocket extends WebSocketClient {
        final LoadClient user;

        LoadSocket(URI server, String name, String partner, MessageCodec codec, String tag) {
            super(server);
            user = new LoadClient(name, partner, codec, tag, this::safeSend);
        }

        private void safeSend(String frame) {
            try {
                send(frame);
            } catch (RuntimeException e) {
                user.countError();   // for example: the connection was closed
            }
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
        }

        @Override
        public void onMessage(String text) {
            user.onFrame(text);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
        }

        @Override
        public void onError(Exception ex) {
            user.countError();
        }
    }

    // ---------- Output ----------

    private static void print(Result r) {
        System.out.println();
        System.out.println("messages sent    : " + r.sent());
        System.out.println("acked by server  : " + r.acked() + "   (without ack: " + (r.sent() - r.acked()) + ")");
        System.out.println("delivered        : " + r.delivered() + "   (lost: " + r.lost() + ", repeated: " + r.duplicates() + ")");
        System.out.println("errors           : " + r.errors());
        System.out.println("frame size       : " + r.frameBytes() + " bytes per message");
        System.out.printf(Locale.ROOT, "throughput       : %.1f messages/s over %.1f s%n", r.throughput(), r.durationMs() / 1000.0);
        System.out.println("ack time (ms)    : " + describe(r.ackTimes()));
        System.out.println("delivery (ms)    : " + describe(r.deliveryTimes()));
    }

    private static String describe(List<Long> times) {
        if (times.isEmpty()) return "no samples";
        return String.format(Locale.ROOT, "avg %.1f | median %d | p95 %d | max %d  (%d samples)",
                LoadStats.average(times), LoadStats.median(times), LoadStats.percentile(times, 95),
                LoadStats.max(times), times.size());
    }

    static void appendCsv(Path file, Result r) throws IOException {
        boolean isNew = !Files.exists(file) || Files.size(file) == 0;
        StringBuilder text = new StringBuilder();
        if (isNew) text.append(CSV_HEADER).append('\n');
        text.append(csvLine(r)).append('\n');
        Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    static String csvLine(Result r) {
        Setup s = r.setup();
        return String.join(",",
                LocalDateTime.now().withNano(0).toString(), s.protocol(), String.valueOf(s.clients()),
                String.valueOf(s.messages()), String.valueOf(s.sizeBytes()), String.valueOf(r.frameBytes()),
                String.valueOf(s.gapMs()), csv(s.host()), csv(s.label()),
                String.valueOf(r.sent()), String.valueOf(r.acked()), String.valueOf(r.delivered()),
                String.valueOf(r.lost()), String.valueOf(r.duplicates()), String.valueOf(r.errors()),
                String.format(Locale.ROOT, "%.2f", r.durationMs() / 1000.0),
                String.format(Locale.ROOT, "%.2f", r.throughput()),
                String.format(Locale.ROOT, "%.2f", LoadStats.average(r.ackTimes())),
                String.valueOf(LoadStats.median(r.ackTimes())), String.valueOf(LoadStats.percentile(r.ackTimes(), 95)),
                String.valueOf(LoadStats.max(r.ackTimes())),
                String.format(Locale.ROOT, "%.2f", LoadStats.average(r.deliveryTimes())),
                String.valueOf(LoadStats.median(r.deliveryTimes())),
                String.valueOf(LoadStats.percentile(r.deliveryTimes(), 95)),
                String.valueOf(LoadStats.max(r.deliveryTimes())));
    }

    /** A CSV field: quoted when it contains a comma, a quote or a new line. */
    static String csv(String field) {
        if (!field.contains(",") && !field.contains("\"") && !field.contains("\n")) return field;
        return "\"" + field.replace("\"", "\"\"") + "\"";
    }

    // ---------- Arguments ----------

    static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (String arg : args) {
            int eq = arg.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("Not understood: \"" + arg + "\" (write key=value)");
            String key = arg.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            if (!KEYS.contains(key)) throw new IllegalArgumentException("Unknown option: " + key);
            options.put(key, arg.substring(eq + 1).trim());
        }
        return options;
    }

    static List<String> protocols(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "json" -> List.of("json");
            case "pipe" -> List.of("pipe");
            case "both" -> List.of("json", "pipe");
            default -> throw new IllegalArgumentException("protocol must be json, pipe or both, not \"" + value + "\"");
        };
    }

    /** "5,10,20" becomes [5, 10, 20]; every number must be at least min. */
    static List<Integer> numbers(String key, String value, int min) {
        List<Integer> result = new ArrayList<>();
        for (String part : value.split(",")) {
            try {
                int n = Integer.parseInt(part.trim());
                if (n < min) throw new IllegalArgumentException(key + " must be at least " + min);
                result.add(n);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + " must be a number (or numbers separated by commas), not \"" + value + "\"");
            }
        }
        return result;
    }
}
