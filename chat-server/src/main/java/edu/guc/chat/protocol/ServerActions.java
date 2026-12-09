package edu.guc.chat.protocol;

import java.util.List;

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

    /** Create an account. Returns null if it worked, or the reason it was refused (e.g. name taken). */
    String register(String username, String password);

    /** Check a password. Returns null if it is right, or the reason the login was refused. */
    String login(String username, String password);

    /** True if this name has an account: then a plain hello is refused and the phone must log in. */
    boolean hasAccount(String username);

    /** The stored messages this user sent or received, oldest first. */
    List<Message> history(String username);
}
