package edu.guc.chat.client;

import java.net.URI;
import java.util.Scanner;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import edu.guc.chat.server.WebChatServer;

/**
 * Part 6: console test client for WebChatServer, a stand-in for a phone.
 * Asks for a name and password, logs in (or registers a new account), then:
 *   name: message   sends a message (to a user, a group, or to yourself)
 *   /dup            resends the last message with the same id (duplicate test)
 *   /bad            sends broken JSON (error test)
 *   /history        asks for your stored messages
 *   bye             leaves
 * The server must run in plain mode (ws).
 */
public class WebTestClient extends WebSocketClient {

    private final String me;
    private final String password;
    /** The last chat message sent, for the /dup test. */
    private JsonObject lastMessage;
    // Login state: the id of the register/login request, the result, the error text, and a latch to wait for the answer.
    private String authId;
    private volatile boolean loggedIn = false;
    private volatile String authError = null;
    private CountDownLatch authAnswer;

    public WebTestClient(URI server, String me, String password) {
        super(server);
        this.me = me;
        this.password = password;
    }

    @Override
    public void onOpen(ServerHandshake handshake) {
        System.out.println("Connected.");
    }

    @Override
    /** Prints what the server sends, and acks every received message like a real phone. */
    public void onMessage(String text) {
        JsonObject msg = JsonParser.parseString(text).getAsJsonObject();
        String type = msg.get("type").getAsString();
        String ackId = msg.has("ackId") ? msg.get("ackId").getAsString() : null;

        if ((type.equals("register") || type.equals("login")) && ackId != null && ackId.equals(authId)) {
            loggedIn = true;
            System.out.println("Logged in as " + me + ".  Type  name: message   (e.g. sara: hello)");
            authAnswer.countDown();
        } else if (type.equals("error") && ackId != null && ackId.equals(authId)) {
            authError = msg.get("body").getAsString();
            authAnswer.countDown();
        } else if (type.equals("msg")) {
            System.out.println("[" + msg.get("from").getAsString() + " -> " + msg.get("to").getAsString() + "] "
                    + msg.get("body").getAsString());
            JsonObject ack = new JsonObject();
            ack.addProperty("type", "ack");
            ack.addProperty("id", UUID.randomUUID().toString());
            ack.addProperty("from", me);
            ack.addProperty("to", msg.get("from").getAsString());
            ack.addProperty("ts", System.currentTimeMillis());
            ack.addProperty("ackId", msg.get("id").getAsString());
            send(ack.toString());
        } else if (type.equals("ack")) {
            System.out.println("   (acked by server: " + ackId.substring(0, Math.min(8, ackId.length())) + ")");
        } else if (type.equals("history")) {
            System.out.println("   History:");
            for (JsonElement e : msg.getAsJsonArray("messages")) {
                JsonObject m = e.getAsJsonObject();
                System.out.println("   [" + m.get("from").getAsString() + " -> " + m.get("to").getAsString() + "] "
                        + m.get("body").getAsString());
            }
        } else if (type.equals("error")) {
            System.out.println("   Server error: " + msg.get("body").getAsString());
        } else {
            System.out.println("   " + text);
        }
    }

    @Override
    public void onClose(int code, String reason, boolean remote) {
        System.out.println("Disconnected from the server.");
    }

    @Override
    public void onError(Exception ex) {
        System.out.println("Error: " + ex.getMessage());
    }

    /** Sends a register or login request and waits up to 5 s for the answer. */
    private boolean auth(String type) throws InterruptedException {
        authId = UUID.randomUUID().toString();
        authError = null;
        authAnswer = new CountDownLatch(1);
        JsonObject request = new JsonObject();
        request.addProperty("type", type);
        request.addProperty("id", authId);
        request.addProperty("from", me);
        request.addProperty("ts", System.currentTimeMillis());
        request.addProperty("body", password);
        send(request.toString());
        if (!authAnswer.await(5, TimeUnit.SECONDS)) {
            System.out.println("No answer from the server.");
            return false;
        }
        return loggedIn;
    }

    /** Tries login first; if the name has no account yet, registers it. */
    private void logIn() throws InterruptedException {
        if (auth("login")) return;
        String loginError = authError;
        if (auth("register")) return;
        if (authError != null && authError.contains("taken")) {
            System.out.println("Could not log in: " + loginError);
        } else {
            System.out.println("Could not log in: " + authError);
        }
    }

    /** Asks the server for every stored message of this user. */
    private void requestHistory() {
        JsonObject request = new JsonObject();
        request.addProperty("type", "history");
        request.addProperty("id", UUID.randomUUID().toString());
        request.addProperty("from", me);
        request.addProperty("ts", System.currentTimeMillis());
        send(request.toString());
    }

    /** Sends one chat message with a new unique id. */
    private void sendChat(String to, String body) {
        JsonObject msg = new JsonObject();
        msg.addProperty("type", "msg");
        msg.addProperty("id", UUID.randomUUID().toString());
        msg.addProperty("from", me);
        msg.addProperty("to", to);
        msg.addProperty("ts", System.currentTimeMillis());
        msg.addProperty("body", body);
        lastMessage = msg;
        send(msg.toString());
        System.out.println("   (sent: " + msg.get("id").getAsString().substring(0, 8) + ")");
    }

    public static void main(String[] args) throws Exception {
        Scanner keyboard = new Scanner(System.in);
        System.out.print("Your name: ");
        String me = keyboard.nextLine().trim();
        System.out.print("Password: ");
        String password = keyboard.nextLine();

        WebTestClient client = new WebTestClient(new URI("ws://localhost:" + WebChatServer.WS_PORT), me, password);
        if (!client.connectBlocking()) {
            System.out.println("Could not connect to the server.");
            return;
        }
        client.logIn();
        if (!client.loggedIn) {
            client.closeBlocking();
            return;
        }

        while (keyboard.hasNextLine()) {
            String line = keyboard.nextLine().trim();
            if (!client.isOpen()) {
                break;
            }
            if (line.equalsIgnoreCase("bye")) {
                break;
            } else if (line.equals("/dup")) {
                if (client.lastMessage != null) {
                    client.send(client.lastMessage.toString());
                    System.out.println("   (resent the same message, same id)");
                }
            } else if (line.equals("/bad")) {
                client.send("{this is not json");
            } else if (line.equals("/history")) {
                client.requestHistory();
            } else if (line.contains(":")) {
                int colon = line.indexOf(':');
                String to = line.substring(0, colon).trim();
                String body = line.substring(colon + 1).trim();
                client.sendChat(to, body);
            } else {
                System.out.println("   Format:  name: message   (e.g. sara: hello)");
            }
        }
        client.closeBlocking();
        System.out.println("Bye.");
    }
}