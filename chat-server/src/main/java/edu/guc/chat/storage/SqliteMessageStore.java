package edu.guc.chat.storage;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * MessageStore kept in one SQLite file. The file survives a server restart, so a message that was
 * saved (and therefore acked) is never lost.
 *
 * One shared connection; every method is synchronized because many client threads call it.
 */
public class SqliteMessageStore implements MessageStore, AutoCloseable {

    private static final String SCHEMA = """
            CREATE TABLE IF NOT EXISTS messages (
              seq       INTEGER PRIMARY KEY AUTOINCREMENT,
              id        TEXT NOT NULL UNIQUE,
              sender    TEXT NOT NULL,
              recipient TEXT NOT NULL,
              ts        INTEGER NOT NULL,
              body      TEXT NOT NULL,
              enc       INTEGER NOT NULL DEFAULT 0,
              delivered INTEGER NOT NULL DEFAULT 0
            )""";

    private static final String COLUMNS = "id, sender, recipient, ts, body, enc";

    private final Connection conn;

    /** path is the database file, e.g. "chat.db". Use ":memory:" for a throw-away database. */
    public SqliteMessageStore(String path) throws SQLException {
        conn = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute(SCHEMA);
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_recipient ON messages(recipient, delivered)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender)");
        }
    }

    /** The same connection is used by UserStore so both live in one file. */
    Connection connection() {
        return conn;
    }

    @Override
    public synchronized boolean save(StoredMessage m) throws SQLException {
        String sql = "INSERT OR IGNORE INTO messages(id, sender, recipient, ts, body, enc) VALUES (?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, m.id());
            ps.setString(2, m.from());
            ps.setString(3, m.to());
            ps.setLong(4, m.ts());
            ps.setString(5, m.body());
            ps.setInt(6, m.enc() ? 1 : 0);
            return ps.executeUpdate() == 1; // 0 means this id was already saved
        }
    }

    @Override
    public synchronized void markDelivered(String id, String recipient) throws SQLException {
        // The recipient is checked so that nobody can mark someone else's message as delivered.
        String sql = "UPDATE messages SET delivered = 1 WHERE id = ? AND recipient = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, recipient);
            ps.executeUpdate();
        }
    }

    @Override
    public synchronized List<StoredMessage> undelivered(String user) throws SQLException {
        return query("SELECT " + COLUMNS + " FROM messages WHERE recipient = ? AND delivered = 0 ORDER BY seq", user);
    }

    @Override
    public synchronized List<StoredMessage> history(String user) throws SQLException {
        return query("SELECT " + COLUMNS + " FROM messages WHERE sender = ?1 OR recipient = ?1 ORDER BY seq", user);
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