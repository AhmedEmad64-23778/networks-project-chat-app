package edu.guc.chat.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class UserStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private String dbPath() {
        return new File(folder.getRoot(), "chat.db").getPath();
    }

    @Test
    public void registeredUserCanLogIn() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            assertTrue(users.register("sara", "secret1"));
            assertTrue(users.login("sara", "secret1"));
        }
    }

    @Test
    public void wrongPasswordAndUnknownUserAreRejected() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            users.register("sara", "secret1");
            assertFalse(users.login("sara", "secret2"));
            assertFalse(users.login("nobody", "secret1"));
            assertFalse(users.login("sara", null));
        }
    }

    @Test
    public void duplicateUsernameIsRejectedAndKeepsTheFirstPassword() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            assertTrue(users.register("sara", "secret1"));
            assertFalse(users.register("sara", "hacker99"));
            assertTrue(users.login("sara", "secret1"));
            assertFalse(users.login("sara", "hacker99"));
        }
    }

    @Test
    public void passwordIsNotStoredAndSaltMakesHashesDifferent() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            users.register("sara", "samepass");
            users.register("judy", "samepass");
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dbPath());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT username, password_hash FROM users ORDER BY username")) {
            rs.next();
            String judy = rs.getString(2);
            rs.next();
            String sara = rs.getString(2);
            assertNotEquals("samepass", sara);
            assertTrue(sara.startsWith("$2")); // BCrypt format
            assertNotEquals("same password, different salt", judy, sara);
        }
    }

    @Test
    public void accountsSurviveReopeningTheDatabase() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            users.register("sara", "secret1");
        }
        try (UserStore users = new UserStore(dbPath())) {
            assertTrue(users.login("sara", "secret1"));
            assertFalse(users.register("sara", "other123"));
        }
    }

    @Test
    public void usersAreListedSortedByName() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            users.register("sara", "secret1");
            users.register("ali", "secret1");
            users.register("judy", "secret1");
            assertEquals(List.of("ali", "judy", "sara"), users.users());
        }
    }

    @Test
    public void badInputIsRefused() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            assertThrows(IllegalArgumentException.class, () -> users.register("", "secret1"));
            assertThrows(IllegalArgumentException.class, () -> users.register(" sara", "secret1"));
            assertThrows(IllegalArgumentException.class, () -> users.register("a".repeat(33), "secret1"));
            assertThrows(IllegalArgumentException.class, () -> users.register("sara", "abc"));
            assertThrows(IllegalArgumentException.class, () -> users.register("sara", "x".repeat(73)));
            assertTrue(users.users().isEmpty());
        }
    }
    @Test
    public void existsOnlyAfterRegistering() throws Exception {
        try (UserStore users = new UserStore(dbPath())) {
            assertFalse(users.exists("sara"));
            users.register("sara", "secret1");
            assertTrue(users.exists("sara"));
            assertFalse(users.exists("Sara")); // names are case sensitive, like the hello name
        }
    }
}