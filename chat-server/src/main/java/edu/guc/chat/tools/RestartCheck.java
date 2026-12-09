package edu.guc.chat.tools;

import edu.guc.chat.protocol.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The rubric's "restart the server, no accepted message is lost" check, scripted.
 *
 *   phase 1 (before the restart):  java ... RestartCheck send
 *       "judy" and "sara" get accounts. sara goes offline. judy sends 10 numbered messages to sara and
 *       waits until the server has acked every one (acked = saved on disk).
 *   -> now stop the server (red square in Eclipse, or Ctrl+C) and start it again.
 *   phase 2 (after the restart):   java ... RestartCheck verify
 *       sara logs in and must receive all 10 messages, in order, once each (they were undelivered).
 *       Her history must contain them. Then judy sends message 1 AGAIN (same id), as a phone would after
 *       a restart: the server must ack it but sara must NOT receive it a second time.
 *
 * Options (key=value): url, protocol (json|pipe), count.
 */
public class RestartCheck {

    private static final String PASSWORD = "restart1";
    private static final String SENDER = "judy";
    private static final String RECEIVER = "sara";
    private static final String TAG = "RC-";

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || !(args[0].equals("send") || args[0].equals("verify"))) {
            System.out.println("usage: RestartCheck send|verify [url=ws://localhost:8080] [protocol=json|pipe] [count=10]");
            return;
        }
        Map<String, String> o = new ConcurrentHashMap<>();
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            if (eq > 0) o.put(args[i].substring(0, eq), args[i].substring(eq + 1));
        }
        String url = o.getOrDefault("url", "ws://localhost:8080");
        String protocol = o.getOrDefault("protocol", "json");
        int count = Integer.parseInt(o.getOrDefault("count", "10"));

        if (args[0].equals("send")) {
            run = Long.toString(System.currentTimeMillis());
            java.nio.file.Files.writeString(STATE, run);
        } else {
            if (!java.nio.file.Files.exists(STATE)) {
                System.out.println("FAIL: run 'send' first (restart-check.txt not found in this folder)");
                return;
            }
            run = java.nio.file.Files.readString(STATE).trim();
        }
        boolean ok = args[0].equals("send") ? send(url, protocol, count) : verify(url, protocol, count);
        System.out.println(ok ? "\nRESULT: PASS" : "\nRESULT: FAIL");
    }

    /** Phase 1 writes a new run token here and phase 2 reads it, so every run uses fresh message ids. */
    private static final java.nio.file.Path STATE = java.nio.file.Path.of("restart-check.txt");
    private static String run = "";

    /** The id of message k is fixed within one run, so phase 2 can resend the very same message. */
    private static String idOf(int k) {
        return "restart-check-" + run + "-" + k;
    }

    // ---------- phase 1 ----------

    private static boolean send(String url, String protocol, int count) throws Exception {
        // sara only needs an account, she stays offline
        WsClient sara = new WsClient(RECEIVER, protocol, f -> { });
        sara.connect(url);
        if (!sara.authenticate(PASSWORD)) return fail(RECEIVER + " login: " + sara.lastAuthError());
        sara.close();
        Thread.sleep(500);

        Map<String, Boolean> acked = new ConcurrentHashMap<>();
        WsClient[] judy = new WsClient[1];
        judy[0] = new WsClient(SENDER, protocol, frame -> {
            try {
                Message m = judy[0].codec().decode(frame);
                if (m.type().equals(Message.ACK)) acked.put(m.ackId(), true);
            } catch (Exception ignored) { }
        });
        judy[0].connect(url);
        if (!judy[0].authenticate(PASSWORD)) return fail(SENDER + " login: " + judy[0].lastAuthError());

        for (int k = 1; k <= count; k++) {
            judy[0].send(Message.msg(idOf(k), SENDER, RECEIVER, System.currentTimeMillis(), TAG + k));
        }
        long deadline = System.currentTimeMillis() + 5000;
        while (acked.size() < count && System.currentTimeMillis() < deadline) Thread.sleep(50);
        judy[0].close();

        System.out.println(acked.size() + " of " + count + " messages acked by the server (an ack means saved).");
        if (acked.size() < count) return fail("not every message was acked");
        System.out.println("\nNow STOP the server and START it again, then run:  RestartCheck verify");
        return true;
    }

    // ---------- phase 2 ----------

    private static boolean verify(String url, String protocol, int count) throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        List<Message> history = new CopyOnWriteArrayList<>();
        WsClient[] sara = new WsClient[1];
        sara[0] = new WsClient(RECEIVER, protocol, frame -> {
            try {
                Message m = sara[0].codec().decode(frame);
                if (m.type().equals(Message.MSG) && m.body().startsWith(TAG)) {
                    received.add(m.body());
                    sara[0].sendReceiverAck(m);
                } else if (m.type().equals(Message.HISTORY)) {
                    history.addAll(sara[0].historyOf(frame));
                }
            } catch (Exception ignored) { }
        });
        sara[0].connect(url);
        if (!sara[0].authenticate(PASSWORD)) return fail(RECEIVER + " login failed after the restart: "
                + sara[0].lastAuthError() + " (accounts lost?)");
        System.out.println(RECEIVER + " logged in after the restart: the account survived.");

        Thread.sleep(2000);   // the missed messages arrive right after login
        sara[0].sendHistoryRequest();
        Thread.sleep(1000);

        boolean ok = true;

        // 1. every message arrived once and in order
        List<String> expected = new ArrayList<>();
        for (int k = 1; k <= count; k++) expected.add(TAG + k);
        if (received.equals(expected)) {
            System.out.println("PASS: all " + count + " undelivered messages arrived once, in order.");
        } else {
            ok = false;
            System.out.println("FAIL: expected " + expected + "\n      got      " + received);
            System.out.println("      (if you ran 'verify' twice, the messages were already delivered the first time.)");
        }

        // 2. history has them
        long inHistory = history.stream().filter(m -> m.id().startsWith("restart-check-" + run + "-")).count();
        if (inHistory >= count) {
            System.out.println("PASS: history contains the messages (" + inHistory + " found).");
        } else {
            ok = false;
            System.out.println("FAIL: history only has " + inHistory + " of " + count + " messages.");
        }

        // 3. a resend of an old id after the restart must not be delivered twice
        WsClient[] judy = new WsClient[1];
        List<String> serverAcks = new CopyOnWriteArrayList<>();
        judy[0] = new WsClient(SENDER, protocol, frame -> {
            try {
                Message m = judy[0].codec().decode(frame);
                if (m.type().equals(Message.ACK)) serverAcks.add(m.ackId());
            } catch (Exception ignored) { }
        });
        judy[0].connect(url);
        if (!judy[0].authenticate(PASSWORD)) return fail(SENDER + " login failed after the restart");
        int before = received.size();
        judy[0].send(Message.msg(idOf(1), SENDER, RECEIVER, System.currentTimeMillis(), TAG + 1));
        Thread.sleep(1500);
        judy[0].close();
        sara[0].close();

        if (serverAcks.contains(idOf(1))) {
            System.out.println("PASS: the resent message was acked again (so the phone stops resending).");
        } else {
            ok = false;
            System.out.println("FAIL: the resent message got no ack.");
        }
        if (received.size() == before) {
            System.out.println("PASS: the resent message was NOT delivered a second time (no duplicate after restart).");
        } else {
            ok = false;
            System.out.println("FAIL: the resent message was delivered again: duplicate after restart.");
        }
        return ok;
    }

    private static boolean fail(String why) {
        System.out.println("FAIL: " + why);
        return false;
    }
}