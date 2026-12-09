package edu.guc.chat.storage;

import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

/** What the server needs from the database layer. */
public interface MessageStore {

    /**
     * Saves a message and remembers who still has to acknowledge it (one person, or every member of a group).
     * Returns false if a message with this id was already saved. Then nothing changes.
     * The message and its recipients are saved together or not at all.
     */
    boolean save(StoredMessage m, Collection<String> recipients) throws SQLException;

    /** Shortcut for a one-to-one message: the only recipient is m.to(). */
    default boolean save(StoredMessage m) throws SQLException {
        return save(m, List.of(m.to()));
    }

    /** The user has acknowledged this message: it no longer needs to be sent to them. */
    void markDelivered(String id, String user) throws SQLException;

    /** Messages this user has not acknowledged yet, in arrival order. */
    List<StoredMessage> undelivered(String user) throws SQLException;

    /** Every message this user sent or was a recipient of (group messages too), in arrival order. */
    List<StoredMessage> history(String user) throws SQLException;
}