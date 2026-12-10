package edu.guc.chat.storage;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.mindrot.jbcrypt.BCrypt;

/**
 * Accounts: register and log in. Passwords are never stored. Only a BCrypt hash is saved, and BCrypt
 * puts a random salt inside every hash, so two users with the same password get different hashes.
 *
 * Use the same file as the messages, e.g. new UserStore("chat.db").
 */
public class UserStore implements AutoCloseable {

    public static final int MAX_USERNAME_LENGTH = 32;
    public static final int MIN_PASSWORD_LENGTH = 4;
    /** BCrypt only reads the first 72 bytes of a password, so longer ones are refused instead of cut. */
    public static final int MAX_PASSWORD_BYTES = 72;

    /** A real hash that nobody knows the password of. Checked when the user does not exist (see login). */
    private static final String DUMMY_HASH = BCrypt.hashpw("not-a-real-password", BCrypt.gensalt());

    private final Connection conn;

    public UserStore(String path) throws SQLException {
        conn = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA synchronous = NORMAL");
            st.execute("""
                    CREATE TABLE IF NOT EXISTS users (
                      username      TEXT PRIMARY KEY,
                      password_hash TEXT NOT NULL
                    )""");
        }
    }

    /**
     * Creates an account. Returns false if the username is already taken.
     * Throws IllegalArgumentException if the username or password is not acceptable.
     */
    public synchronized boolean register(String username, String password) throws SQLException {
        checkUsername(username);
        checkPassword(password);
        String hash = BCrypt.hashpw(password, BCrypt.gensalt());
        // INSERT OR IGNORE: the PRIMARY KEY makes the database itself refuse a second "sara",
        // even if two clients register the same name at the same moment.
        String sql = "INSERT OR IGNORE INTO users(username, password_hash) VALUES (?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, hash);
            return ps.executeUpdate() == 1;
        }
    }

    /** True only if the user exists and the password is right. Wrong password and unknown user look the same. */
    public synchronized boolean login(String username, String password) throws SQLException {
        if (username == null || password == null) return false;
        String hash = null;
        try (PreparedStatement ps = conn.prepareStatement("SELECT password_hash FROM users WHERE username = ?")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) hash = rs.getString(1);
            }
        }
        if (hash == null) {
            // Spend the same time as a real check, so response time does not reveal which names exist.
            BCrypt.checkpw(password, DUMMY_HASH);
            return false;
        }
        return BCrypt.checkpw(password, hash);
    }
    /** True if this username has an account. */
    public synchronized boolean exists(String username) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM users WHERE username = ?")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
    
    /** All usernames, sorted. The page uses this to show who you can chat with. */
    public synchronized List<String> users() throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT username FROM users ORDER BY username")) {
            while (rs.next()) names.add(rs.getString(1));
        }
        return names;
    }

    private static void checkUsername(String u) {
        if (u == null || u.isEmpty() || !u.equals(u.strip()))
            throw new IllegalArgumentException("username must not be empty or start/end with a space");
        if (u.length() > MAX_USERNAME_LENGTH)
            throw new IllegalArgumentException("username is longer than " + MAX_USERNAME_LENGTH);
    }

    private static void checkPassword(String p) {
        if (p == null || p.length() < MIN_PASSWORD_LENGTH)
            throw new IllegalArgumentException("password needs at least " + MIN_PASSWORD_LENGTH + " characters");
        if (p.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES)
            throw new IllegalArgumentException("password is too long");
    }

    @Override
    public synchronized void close() throws SQLException {
        conn.close();
    }
}