package edu.guc.chat.storage;

import java.sql.SQLException;
import java.util.List;

/** What the server needs from the database layer (agreed with Student 1). */
public interface MessageStore {

    /** Saves a message. Returns false if a message with this id already exists. */
    boolean save(StoredMessage m) throws SQLException;

    /** Marks a message as delivered once the recipient has acknowledged it. */
    void markDelivered(String id, String recipient) throws SQLException;

    /** Messages for this user that were not acknowledged yet, in arrival order. */
    List<StoredMessage> undelivered(String user) throws SQLException;

    /** Full history of this user (sent and received), in arrival order. */
    List<StoredMessage> history(String user) throws SQLException;
}