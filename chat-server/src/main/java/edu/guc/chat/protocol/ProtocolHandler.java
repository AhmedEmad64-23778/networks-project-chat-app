package edu.guc.chat.protocol;

/**
 * Applies the protocol rules to one connection: hello, ack, dedup, errors.
 * The server core creates one per WebSocket and gives it every frame that arrives.
 */
public class ProtocolHandler {
    private static final MessageCodec JSON = new JsonCodec();
    private static final MessageCodec PIPE = new PipeCodec();

    private final DedupStore dedup;
    private final ServerActions server;
    private volatile MessageCodec codec = JSON; // until the first frame tells us
    private boolean codecChosen = false;
    private String username = null;             // until hello

    public ProtocolHandler(DedupStore dedup, ServerActions server) {
        this.dedup = dedup;
        this.server = server;
    }

    /** Send a message to this phone, in the protocol this phone speaks. */
    public void send(Message m) {
        server.sendText(codec.encode(m));
    }

    public String protocolName() {
        return codec.name();
    }

    /** Call this for every text frame received from the phone. It never throws. */
    public void onFrame(String frame) {
        try {
            chooseCodec(frame);
            Message m = codec.decode(frame);
            switch (m.type()) {
                case Message.HELLO -> handleHello(m);
                case Message.MSG -> handleMsg(m);
                case Message.ACK -> handleAck(m);
                default -> send(Message.error("unknown type"));
            }
        } catch (CodecException e) {
            send(Message.error(e.getMessage()));
        } catch (RuntimeException e) {
            send(Message.error("server error"));
        }
    }

    /** The first frame decides: JSON always starts with "{", a pipe frame never does. */
    private void chooseCodec(String frame) {
        if (codecChosen) return;
        codec = frame.stripLeading().startsWith("{") ? JSON : PIPE;
        codecChosen = true;
    }

    private void handleHello(Message m) {
        username = m.from();
        server.onHello(username);
    }

    private void handleMsg(Message m) throws CodecException {
        checkSender(m);
        if (dedup.firstTime(m.id())) {
            try {
                server.onMessage(m);
            } catch (RuntimeException e) {
                dedup.forget(m.id()); // not saved, so no ack: the phone will send it again
                throw e;
            }
        }
        // Ack after saving, so an acked message is never lost. Duplicates are acked too,
        // because the phone only resends when it missed our first ack.
        send(Message.serverAck(m.id(), System.currentTimeMillis()));
    }

    private void handleAck(Message m) throws CodecException {
        checkSender(m);
        server.onReceiverAck(m);
    }

    private void checkSender(Message m) throws CodecException {
        if (username == null) throw new CodecException("say hello first");
        if (!username.equals(m.from())) throw new CodecException("wrong sender");
    }
}
