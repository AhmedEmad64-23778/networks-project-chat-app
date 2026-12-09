package edu.guc.chat.storage;

/**
 * One chat message as it is saved in the database.
 * body is plain text, or base64 ciphertext when enc is true (the client needs enc to know it must decrypt).
 */
public record StoredMessage(String id, String from, String to, long ts, String body, boolean enc) {}