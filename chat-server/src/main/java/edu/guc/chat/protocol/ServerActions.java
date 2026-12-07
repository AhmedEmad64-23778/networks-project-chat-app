package edu.guc.chat.protocol;

/** What the protocol needs from the server core (role 1 implements this, one object per connection). */
public interface ServerActions {
    /** Write this text to the connection's WebSocket. */
    void sendText(String frame);

    /** This connection belongs to username: register it and send the messages it missed. */
    void onHello(String username);

    /** A new, non-duplicate message: save it, then forward it if the recipient is online. Throw if saving fails. */
    void onMessage(Message message);

    /** ack.from() confirmed receiving ack.ackId(): it no longer needs to be sent to that user. */
    void onReceiverAck(Message ack);
}
