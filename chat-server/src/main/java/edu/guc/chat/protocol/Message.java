package edu.guc.chat.protocol;

/**
 * One chat message, independent of how it is written on the wire.
 * Both codecs turn text into this object and back. A field that is not used is "" (or 0 / false).
 */
public record Message(String type, String id, String from, String to,
                      long ts, String body, boolean enc, String ackId) {

    public static final String MSG = "msg";
    public static final String ACK = "ack";
    public static final String HELLO = "hello";
    public static final String ERROR = "error";
    public static final String REGISTER = "register";
    public static final String LOGIN = "login";
    public static final String HISTORY = "history";

    /** Replaces null with "" so the rest of the code never has to check for null. */
    public Message {
        type = orEmpty(type);
        id = orEmpty(id);
        from = orEmpty(from);
        to = orEmpty(to);
        body = orEmpty(body);
        ackId = orEmpty(ackId);
    }

    public static Message msg(String id, String from, String to, long ts, String body) {
        return new Message(MSG, id, from, to, ts, body, false, "");
    }

    /** Server -> sender: "I received your message". */
    public static Message serverAck(String ackId, long ts) {
        return new Message(ACK, "", "", "", ts, "", false, ackId);
    }

    /** Receiving phone -> server: "I received message ackId". */
    public static Message receiverAck(String id, String from, String to, long ts, String ackId) {
        return new Message(ACK, id, from, to, ts, "", false, ackId);
    }

    public static Message hello(String from) {
        return new Message(HELLO, "", from, "", 0, "", false, "");
    }

    public static Message error(String reason) {
        return new Message(ERROR, "", "", "", 0, reason, false, "");
    }

    /** An error that answers one request (register, login, history): ackId = the request's id. */
    public static Message error(String reason, String ackId) {
        return new Message(ERROR, "", "", "", 0, reason, false, ackId);
    }

    /** Phone -> server: create an account (body = password). */
    public static Message register(String id, String from, long ts, String password) {
        return new Message(REGISTER, id, from, "", ts, password, false, "");
    }

    /** Phone -> server: log in (body = password). */
    public static Message login(String id, String from, long ts, String password) {
        return new Message(LOGIN, id, from, "", ts, password, false, "");
    }

    /** Phone -> server: send me my stored messages. */
    public static Message historyRequest(String id, String from, long ts) {
        return new Message(HISTORY, id, from, "", ts, "", false, "");
    }

    /** Server -> phone: register or login worked. type is REGISTER or LOGIN, ackId = the request's id. */
    public static Message authOk(String type, String ackId, long ts) {
        return new Message(type, "", "", "", ts, "", false, ackId);
    }

    /** Checks the required fields of each type. Both codecs call this after decoding. */
    void validate() throws CodecException {
        require("type", type);
        switch (type) {
            case MSG -> { require("id", id); require("from", from); require("to", to); }
            case ACK -> require("ackId", ackId);
            case HELLO -> require("from", from);
            case REGISTER, LOGIN, HISTORY -> {
                // a request needs id and from; a reply from the server only has ackId
                if (ackId.isEmpty()) { require("id", id); require("from", from); }
            }
            default -> { }
        }
    }

    private static void require(String name, String value) throws CodecException {
        if (value.isEmpty()) throw new CodecException("missing " + name);
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }
}
