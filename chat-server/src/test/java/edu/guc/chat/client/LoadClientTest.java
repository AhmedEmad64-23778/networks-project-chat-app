package edu.guc.chat.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.Test;

import edu.guc.chat.client.LoadClient;
import edu.guc.chat.protocol.DedupStore;
import edu.guc.chat.protocol.JsonCodec;
import edu.guc.chat.protocol.Message;
import edu.guc.chat.protocol.MessageCodec;
import edu.guc.chat.protocol.PipeCodec;
import edu.guc.chat.protocol.ProtocolHandler;
import edu.guc.chat.protocol.ServerActions;

/**
 * Plugs LoadClient straight into the real ProtocolHandler, with a tiny in-memory server
 * (no network, no database), to check that the load test counts correctly for both protocols.
 */
public class LoadClientTest {

    private static final String TAG = "rabc123:";

    /** A minimal server: accounts and routing in memory. The protocol rules are the real ProtocolHandler. */
    private static class MiniServer {
        final DedupStore dedup = new DedupStore(60_000);
        final Map<String, String> accounts = new ConcurrentHashMap<>();
        final Map<String, Connection> online = new ConcurrentHashMap<>();

        class Connection implements ServerActions {
            ProtocolHandler handler;
            LoadClient client;

            public void sendText(String frame) { client.onFrame(frame); }
            public void onHello(String username) { online.put(username, this); }
            public void onMessage(Message m) {
                Connection to = online.get(m.to());
                if (to != null) to.handler.send(m);
            }
            public void onReceiverAck(Message ack) { }
            public String register(String user, String pw) {
                return accounts.putIfAbsent(user, pw) == null ? null : "This username is taken.";
            }
            public String login(String user, String pw) {
                return pw.equals(accounts.get(user)) ? null : "Wrong username or password.";
            }
            public boolean hasAccount(String user) { return accounts.containsKey(user); }
            public List<Message> history(String user) { return List.of(); }
        }

        /** A phone wired directly to the server: what the phone sends goes into the handler, no socket. */
        LoadClient connect(String name, String partner, MessageCodec codec) {
            Connection c = new Connection();
            c.handler = new ProtocolHandler(dedup, c);
            c.client = new LoadClient(name, partner, codec, TAG, frame -> c.handler.onFrame(frame));
            return c.client;
        }
    }

    @Test
    public void ringOfPhonesLosesAndRepeatsNothingInBothProtocols() throws Exception {
        for (MessageCodec codec : List.of(new JsonCodec(), new PipeCodec())) {
            MiniServer server = new MiniServer();
            List<LoadClient> phones = new ArrayList<>();
            for (int i = 0; i < 4; i++) phones.add(server.connect("load-" + i, "load-" + ((i + 1) % 4), codec));
            for (LoadClient p : phones) assertTrue(codec.name(), p.logIn(1000));

            for (LoadClient p : phones) p.sendMessages(5, 0, 60);

            for (LoadClient p : phones) {
                assertEquals(codec.name(), 5, p.sent());
                assertEquals(codec.name(), 5, p.acked());
                assertEquals(codec.name(), 5, p.delivered());
                assertEquals(codec.name(), 0, p.duplicates());
                assertEquals(codec.name(), 0, p.errors());
                assertEquals(5, p.ackTimes().size());
                assertEquals(5, p.deliveryTimes().size());
            }
        }
    }

    @Test
    public void unknownAccountIsRegisteredAndThenCanLogInAgain() throws Exception {
        MiniServer server = new MiniServer();
        LoadClient first = server.connect("load-0", "load-1", new JsonCodec());
        assertTrue(first.logIn(1000));                                  // login fails, register works
        assertEquals(LoadClient.PASSWORD, server.accounts.get("load-0"));

        LoadClient again = server.connect("load-0", "load-1", new PipeCodec());
        assertTrue(again.logIn(1000));                                  // now the login works
    }

    @Test
    public void wrongPasswordOfAnExistingAccountIsNotLoggedIn() throws Exception {
        MiniServer server = new MiniServer();
        server.accounts.put("load-0", "somebody-elses-password");
        LoadClient phone = server.connect("load-0", "load-1", new JsonCodec());
        assertFalse(phone.logIn(1000));
    }

    @Test
    public void aMessageThatArrivesTwiceIsCountedAsARepeat() throws Exception {
        MessageCodec codec = new JsonCodec();
        List<String> sentByClient = new ArrayList<>();
        LoadClient phone = new LoadClient("load-1", "load-0", codec, TAG, sentByClient::add);
        String frame = codec.encode(Message.msg("same-id", "load-0", "load-1", System.currentTimeMillis(), TAG + "hello"));

        phone.onFrame(frame);
        phone.onFrame(frame);

        assertEquals(1, phone.delivered());
        assertEquals(1, phone.duplicates());
        assertEquals("a real phone acks every copy", 2, sentByClient.size());
    }

    @Test
    public void messagesOfAnEarlierRunAreAckedButNotCounted() throws Exception {
        MessageCodec codec = new PipeCodec();
        List<String> sentByClient = new ArrayList<>();
        LoadClient phone = new LoadClient("load-1", "load-0", codec, TAG, sentByClient::add);

        phone.onFrame(codec.encode(Message.msg("old", "load-0", "load-1", 1, "rOLD999:leftover")));

        assertEquals(0, phone.delivered());
        assertEquals(0, phone.duplicates());
        assertEquals(1, sentByClient.size());
    }

    @Test
    public void bodyHasTheRequestedSizeAndIsNeverShorterThanItsLabel() {
        LoadClient phone = new LoadClient("load-1", "load-0", new JsonCodec(), TAG, f -> { });
        assertEquals(300, phone.body(7, 300).length());
        assertTrue(phone.body(7, 3).startsWith(TAG + "load-1#7"));
    }

    @Test
    public void garbageFromTheServerIsCountedAsAnError() {
        LoadClient phone = new LoadClient("load-1", "load-0", new JsonCodec(), TAG, f -> { });
        phone.onFrame("{this is not json");
        assertEquals(1, phone.errors());
    }
}
