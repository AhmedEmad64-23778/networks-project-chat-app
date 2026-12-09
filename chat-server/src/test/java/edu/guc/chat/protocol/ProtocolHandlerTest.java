package edu.guc.chat.protocol;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ProtocolHandlerTest {
    /** A fake server that only records what it was asked to do. */
    private static class FakeServer implements ServerActions {
        final List<String> sent = new ArrayList<>();
        final List<String> users = new ArrayList<>();
        final List<Message> messages = new ArrayList<>();
        final List<Message> acks = new ArrayList<>();
        boolean broken = false;

        public void sendText(String frame) { sent.add(frame); }
        public void onHello(String username) { users.add(username); }
        public void onReceiverAck(Message ack) { acks.add(ack); }
        public void onMessage(Message m) {
            if (broken) throw new IllegalStateException("database down");
            messages.add(m);
        }

        final Map<String, String> accounts = new HashMap<>();
        public String register(String user, String password) {
            return accounts.putIfAbsent(user, password) == null ? null : "This username is taken.";
        }
        public String login(String user, String password) {
            return password.equals(accounts.get(user)) ? null : "Wrong username or password.";
        }
        public boolean hasAccount(String user) { return accounts.containsKey(user); }
        public List<Message> history(String user) { return messages; }
    }

    private static final Message HI = Message.msg("1", "judy", "sara", 5, "hi");

    private final FakeServer server = new FakeServer();
    private final ProtocolHandler handler = new ProtocolHandler(new DedupStore(60_000), server);

    private void receive(MessageCodec c, Message... ms) {
        for (Message m : ms) handler.onFrame(c.encode(m));
    }

    @Test
    public void duplicateIsAckedTwiceButDeliveredOnce() throws Exception {
        for (MessageCodec c : List.of(new JsonCodec(), new PipeCodec())) {
            FakeServer s = new FakeServer();
            ProtocolHandler h = new ProtocolHandler(new DedupStore(60_000), s);
            for (Message m : List.of(Message.hello("judy"), HI, HI)) h.onFrame(c.encode(m));
            assertEquals(c.name(), h.protocolName());
            assertEquals(List.of("judy"), s.users);
            assertEquals(List.of(HI), s.messages);
            assertEquals(2, s.sent.size());
            for (String f : s.sent) assertEquals("1", c.decode(f).ackId());
        }
    }

    @Test
    public void receiverAckReachesTheServer() {
        Message ack = Message.receiverAck("2", "judy", "sara", 5, "9");
        receive(new JsonCodec(), Message.hello("judy"), ack);
        assertEquals(List.of(ack), server.acks);
    }

    @Test
    public void helloMustComeFirstAndSenderCannotBeFaked() {
        receive(new JsonCodec(), HI);
        assertTrue(server.sent.get(0).contains("say hello first"));
        receive(new JsonCodec(), Message.hello("sara"), HI);
        assertTrue(server.sent.get(1).contains("wrong sender"));
        assertTrue(server.messages.isEmpty());
    }

    @Test
    public void garbageGetsAnErrorAndTheConnectionKeepsWorking() {
        receive(new JsonCodec(), Message.hello("judy"));
        handler.onFrame("{oops");
        assertEquals("{\"type\":\"error\",\"body\":\"bad JSON\"}", server.sent.get(0));
        receive(new JsonCodec(), HI);
        assertEquals(1, server.messages.size());
    }

    @Test
    public void messageThatCouldNotBeSavedIsNotAckedAndCanBeRetried() {
        server.broken = true;
        receive(new JsonCodec(), Message.hello("judy"), HI);
        assertTrue(server.sent.get(0).contains("server error"));
        server.broken = false;
        receive(new JsonCodec(), HI);
        assertEquals(1, server.messages.size());
        assertTrue(server.sent.get(1).contains("ackId"));
    }

    @Test
    public void registerAndLoginAnswerTheRequestAndCountAsHello() throws Exception {
        for (MessageCodec c : List.of(new JsonCodec(), new PipeCodec())) {
            FakeServer s = new FakeServer();
            ProtocolHandler h = new ProtocolHandler(new DedupStore(60_000), s);
            h.onFrame(c.encode(Message.register("r1", "judy", 1, "pw")));
            Message ok = c.decode(s.sent.get(0));
            assertEquals(Message.REGISTER, ok.type());
            assertEquals("r1", ok.ackId());
            assertEquals(List.of("judy"), s.users);
            h.onFrame(c.encode(HI));                       // logged in, so judy can send
            assertEquals(List.of(HI), s.messages);

            ProtocolHandler other = new ProtocolHandler(new DedupStore(60_000), s);
            other.onFrame(c.encode(Message.login("l1", "judy", 2, "wrong")));
            Message refused = c.decode(s.sent.get(2));
            assertEquals(Message.ERROR, refused.type());
            assertEquals("l1", refused.ackId());
            other.onFrame(c.encode(Message.login("l2", "judy", 3, "pw")));
            assertEquals(Message.LOGIN, c.decode(s.sent.get(3)).type());
        }
    }

    @Test
    public void helloCannotTakeANameThatHasAnAccount() {
        server.accounts.put("judy", "pw");
        receive(new JsonCodec(), Message.hello("judy"), HI);
        assertTrue(server.sent.get(0).contains("log in first"));
        assertTrue(server.users.isEmpty());
        assertTrue(server.messages.isEmpty());
    }

    @Test
    public void historyNeedsLoginAndReturnsTheMessages() throws Exception {
        receive(new JsonCodec(), Message.historyRequest("h0", "judy", 1));
        assertTrue(server.sent.get(0).contains("say hello first"));
        receive(new JsonCodec(), Message.register("r1", "judy", 1, "pw"), HI,
                Message.historyRequest("h1", "judy", 2));
        String reply = server.sent.get(server.sent.size() - 1);
        assertTrue(reply.startsWith("{\"type\":\"history\""));
        assertTrue(reply.contains("\"ackId\":\"h1\""));
        assertTrue(reply.contains("\"messages\":[{\"type\":\"msg\",\"id\":\"1\""));
    }

    @Test
    public void pipeHistoryFitsInOneFrame() throws Exception {
        PipeCodec pipe = new PipeCodec();
        Message tricky = Message.msg("2", "judy", "sara", 6, "a|b\nc");
        String frame = pipe.encodeHistory("h1", 9, List.of(HI, tricky));
        Message reply = pipe.decode(frame);
        assertEquals(Message.HISTORY, reply.type());
        assertEquals("h1", reply.ackId());
        String[] lines = reply.body().split("\n");
        assertEquals(2, lines.length);
        assertEquals(HI, pipe.decode(lines[0]));
        assertEquals(tricky, pipe.decode(lines[1]));
        assertFalse(frame.contains("\n"));
    }
}
