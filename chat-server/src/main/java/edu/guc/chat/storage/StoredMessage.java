package edu.guc.chat.storage;

/** One chat message as it is saved in the database. */
public record StoredMessage(String id, String from, String to, long ts, String body) {}