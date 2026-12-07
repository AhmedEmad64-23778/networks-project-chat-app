package edu.guc.chat.protocol;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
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
}
