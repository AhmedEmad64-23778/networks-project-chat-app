package edu.guc.chat.tools;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import edu.guc.chat.protocol.CodecException;
import edu.guc.chat.protocol.JsonCodec;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.MessageCodec;
import edu.guc.chat.protocol.PipeCodec;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A scripted phone for the tools (load test and restart check). It uses Java's built-in WebSocket and
 * Role 2's codecs, so it speaks protocol 1 (JSON) or protocol 2 (PIPE) exactly like the real page.
 *
 * Every frame that is not part of the login goes to the handler given at construction.
 */
public class WsClient implements WebSocket.Listener {

    public final String name;
    private final MessageCodec codec;
    private final Consumer<String> frameHandler;
    private final StringBuilder partial = new StringBuilder();

    private WebSocket ws;
    private volatile String authId;
    private volatile boolean authOk;
    private volatile String authError;
    private volatile CountDownLatch authAnswer = new CountDownLatch(1);

    public WsClient(String name, String protocol, Consumer<String> frameHandler) {
        this.name = name;
        this.codec = protocol.equalsIgnoreCase("pipe") ? new PipeCodec() : new JsonCodec();
        this.frameHandler = frameHandler;
    }

    public MessageCodec codec() {
        return codec;
    }

    /** Opens the connection. Throws if the server cannot be reached. */
    public void connect(String url) throws Exception {
        ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .buildAsync(URI.create(url), this).get(10, TimeUnit.SECONDS);
    }

    public boolean isOpen() {
        return ws != null && !ws.isInputClosed() && !ws.isOutputClosed();
    }

    /** Logs in; if the account does not exist yet, registers it. Returns true when the server accepted. */
    public boolean authenticate(String password) throws Exception {
        if (request(Message.LOGIN, password)) return true;
        return request(Message.REGISTER, password);
    }

    private boolean request(String type, String password) throws Exception {
        authId = UUID.randomUUID().toString();
        authOk = false;
        authError = null;
        authAnswer = new CountDownLatch(1);
        long now = System.currentTimeMillis();
        send(type.equals(Message.LOGIN) ? Message.login(authId, name, now, password)
                                        : Message.register(authId, name, now, password));
        return authAnswer.await(5, TimeUnit.SECONDS) && authOk;
    }

    public String lastAuthError() {
        return authError;
    }

    /** One WebSocket frame. The JDK allows one send at a time, so sends are serialised and waited for. */
    public synchronized void send(Message m) throws Exception {
        ws.sendText(codec.encode(m), true).get(10, TimeUnit.SECONDS);
    }

    public void sendHistoryRequest() throws Exception {
        send(Message.historyRequest(UUID.randomUUID().toString(), name, System.currentTimeMillis()));
    }

    /** Tells the receiving side "I got message id", exactly like a phone does. */
    public void sendReceiverAck(Message received) throws Exception {
        send(Message.receiverAck(UUID.randomUUID().toString(), name, received.from(),
                System.currentTimeMillis(), received.id()));
    }

    /** The stored messages inside a history reply frame. */
    public List<Message> historyOf(String frame) throws CodecException {
        List<Message> out = new ArrayList<>();
        if (codec instanceof JsonCodec) {
            JsonObject o = JsonParser.parseString(frame).getAsJsonObject();
            if (o.has("messages")) {
                for (JsonElement e : o.getAsJsonArray("messages")) out.add(codec.decode(e.toString()));
            }
        } else {
            String body = codec.decode(frame).body();
            if (!body.isEmpty()) for (String line : body.split("\n")) out.add(codec.decode(line));
        }
        return out;
    }

    public void close() {
        if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
    }

    // ---------- WebSocket.Listener ----------

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            String frame = partial.toString();
            partial.setLength(0);
            handle(frame);
        }
        webSocket.request(1);
        return null;
    }

    private void handle(String frame) {
        try {
            Message m = codec.decode(frame);
            if (authId != null && m.ackId().equals(authId)) {
                if (m.type().equals(Message.ERROR)) authError = m.body();
                else authOk = true;
                authAnswer.countDown();
                return;
            }
        } catch (CodecException ignored) {
            // not a normal message (e.g. a history reply); the handler decides what to do with it
        }
        frameHandler.accept(frame);
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        System.out.println(name + ": connection error: " + error);
    }
}