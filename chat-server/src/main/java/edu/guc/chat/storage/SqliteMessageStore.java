package edu.guc.chat.storage;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * MessageStore kept in one SQLite file. The file survives a server restart, so a message that was
 * saved (and therefore acked) is never lost.
 *
 * Two tables: "messages" holds each message once; "deliveries" holds one row per recipient, so a
 * group message can be acknowledged member by member.
 *
 * One shared connection; every method is synchronized because many client threads call it.
 */
public class SqliteMessageStore implements MessageStore, AutoCloseable {

    private static final String MESSAGES = """
            CREATE TABLE IF NOT EXISTS messages (
              seq       INTEGER PRIMARY KEY AUTOINCREMENT,
              id        TEXT NOT NULL UNIQUE,
              sender    TEXT NOT NULL,
              recipient TEXT NOT NULL,
              ts        INTEGER NOT NULL,
              body      TEXT NOT NULL,
              enc       INTEGER NOT NULL DEFAULT 0
            )""";

    private static final String DELIVERIES = """
            CREATE TABLE IF NOT EXISTS deliveries (
              msg_id    TEXT NOT NULL,
              recipient TEXT NOT NULL,
              delivered INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (msg_id, recipient)
            )""";

    private final Connection conn;

    /** path is the database file, e.g. "chat.db". Use ":memory:" for a throw-away database. */
    public SqliteMessageStore(String path) throws SQLException {
        conn = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA synchronous = NORMAL");
            st.execute(MESSAGES);
            st.execute(DELIVERIES);
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_deliveries_recipient ON deliveries(recipient, delivered)");
        }
    }

    @Override
    public synchronized boolean save(StoredMessage m, Collection<String> recipients) throws SQLException {
        conn.setAutoCommit(false); // one transaction: the message and its recipients, all or nothing
        try {
            boolean isNew;
            // INSERT OR IGNORE: the UNIQUE id makes the database itself refuse a second copy.
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO messages(id, sender, recipient, ts, body, enc) VALUES (?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, m.id());
                ps.setString(2, m.from());
                ps.setString(3, m.to());
                ps.setLong(4, m.ts());
                ps.setString(5, m.body());
                ps.setInt(6, m.enc() ? 1 : 0);
                isNew = ps.executeUpdate() == 1; // 0 means this id was already saved
            }
            if (isNew) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT OR IGNORE INTO deliveries(msg_id, recipient) VALUES (?, ?)")) {
                    for (String r : recipients) {
                        ps.setString(1, m.id());
                        ps.setString(2, r);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            conn.commit();
            return isNew;
        } catch (SQLException | RuntimeException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
    }

    @Override
    public synchronized void markDelivered(String id, String user) throws SQLException {
        // Matching on the user too means nobody can mark someone else's message as delivered.
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE deliveries SET delivered = 1 WHERE msg_id = ? AND recipient = ?")) {
            ps.setString(1, id);
            ps.setString(2, user);
            ps.executeUpdate();
        }
    }

    @Override
    public synchronized List<StoredMessage> undelivered(String user) throws SQLException {
        return query("""
                SELECT m.id, m.sender, m.recipient, m.ts, m.body, m.enc
                FROM messages m JOIN deliveries d ON d.msg_id = m.id
                WHERE d.recipient = ? AND d.delivered = 0
                ORDER BY m.seq""", user);
    }

    @Override
    public synchronized List<StoredMessage> history(String user) throws SQLException {
        return query("""
                SELECT id, sender, recipient, ts, body, enc FROM messages
                WHERE sender = ?1 OR id IN (SELECT msg_id FROM deliveries WHERE recipient = ?1)
                ORDER BY seq""", user);
    }

    private List<StoredMessage> query(String sql, String user) throws SQLException {
        List<StoredMessage> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, user);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new StoredMessage(rs.getString("id"), rs.getString("sender"),
                            rs.getString("recipient"), rs.getLong("ts"), rs.getString("body"),
                            rs.getInt("enc") == 1));
                }
            }
        }
        return result;
    }

    @Override
    public synchronized void close() throws SQLException {
        conn.close();
    }
}