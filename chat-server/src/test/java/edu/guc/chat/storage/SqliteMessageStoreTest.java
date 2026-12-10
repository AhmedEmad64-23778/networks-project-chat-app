package edu.guc.chat.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SqliteMessageStoreTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static StoredMessage msg(String id, String from, String to, String body) {
        return new StoredMessage(id, from, to, 1000, body, false);
    }

    @Test
    public void savingTheSameIdTwiceKeepsOneRow() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            assertTrue(store.save(msg("1", "judy", "sara", "hi")));
            assertFalse(store.save(msg("1", "judy", "sara", "hi again")));
            List<StoredMessage> h = store.history("sara");
            assertEquals(1, h.size());
            assertEquals("hi", h.get(0).body());
        }
    }

    @Test
    public void messageLeavesUndeliveredOnlyAfterMarkDelivered() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            store.save(msg("1", "judy", "sara", "a"));
            store.save(msg("2", "judy", "sara", "b"));
            assertEquals(2, store.undelivered("sara").size());

            store.markDelivered("1", "sara");

            List<StoredMessage> left = store.undelivered("sara");
            assertEquals(1, left.size());
            assertEquals("2", left.get(0).id());
            assertEquals(2, store.history("sara").size()); // history keeps delivered messages
        }
    }

    @Test
    public void onlyTheRecipientCanMarkDelivered() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            store.save(msg("1", "judy", "sara", "a"));
            store.markDelivered("1", "mallory");
            assertEquals(1, store.undelivered("sara").size());
        }
    }

    @Test
    public void listsAreInArrivalOrderNotTimestampOrder() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            // second message has an earlier timestamp (a phone with a wrong clock)
            store.save(new StoredMessage("1", "judy", "sara", 5000, "first", false));
            store.save(new StoredMessage("2", "judy", "sara", 1000, "second", false));
            List<StoredMessage> h = store.history("sara");
            assertEquals("1", h.get(0).id());
            assertEquals("2", h.get(1).id());
        }
    }

    @Test
    public void historyHasSentAndReceivedButNotOtherPeoplesChats() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            store.save(msg("1", "judy", "sara", "to sara"));
            store.save(msg("2", "sara", "judy", "from sara"));
            store.save(msg("3", "ali", "omar", "private"));
            assertEquals(2, store.history("sara").size());
            assertEquals(1, store.undelivered("judy").size()); // judy has not acked message 2 yet
            assertEquals(1, store.history("ali").size());
        }
    }

    @Test
    public void textAndEncryptedFlagSurviveUnchanged() throws Exception {
        String nasty = "مرحبا 😀 \"q\" a|b \\n \\ line1\nline2\r\nend";
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            store.save(new StoredMessage("1", "judy", "sara", 1, nasty, false));
            store.save(new StoredMessage("2", "judy", "sara", 2, "Zm9vYmFy", true));
            List<StoredMessage> h = store.history("sara");
            assertEquals(nasty, h.get(0).body());
            assertFalse(h.get(0).enc());
            assertTrue(h.get(1).enc());
        }
    }

    @Test
    public void dataIsStillThereAfterClosingAndReopening() throws Exception {
        File db = new File(folder.getRoot(), "chat.db");
        try (SqliteMessageStore store = new SqliteMessageStore(db.getPath())) {
            store.save(msg("1", "judy", "sara", "survives restart"));
        }
        try (SqliteMessageStore store = new SqliteMessageStore(db.getPath())) {
            assertEquals(1, store.undelivered("sara").size());
            assertFalse("a resent message must still be recognised as a duplicate",
                    store.save(msg("1", "judy", "sara", "survives restart")));
        }
    }
    @Test
    public void groupMessageIsTrackedPerMember() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            StoredMessage m = msg("g1", "sara", "Team", "hello team");
            assertTrue(store.save(m, List.of("ali", "judy")));

            assertEquals(1, store.undelivered("ali").size());
            assertEquals(1, store.undelivered("judy").size());
            assertEquals(0, store.undelivered("sara").size()); // the sender does not wait for her own message

            store.markDelivered("g1", "ali");

            assertEquals(0, store.undelivered("ali").size());
            assertEquals("judy has not acked yet", 1, store.undelivered("judy").size());
            // everyone involved sees it in their history, nobody else does
            assertEquals(1, store.history("ali").size());
            assertEquals(1, store.history("judy").size());
            assertEquals(1, store.history("sara").size());
            assertEquals(0, store.history("omar").size());
        }
    }

    @Test
    public void aDuplicateSaveDoesNotAddRecipients() throws Exception {
        try (SqliteMessageStore store = new SqliteMessageStore(":memory:")) {
            assertTrue(store.save(msg("g1", "sara", "Team", "hi"), List.of("ali")));
            assertFalse(store.save(msg("g1", "sara", "Team", "hi"), List.of("ali", "judy")));
            assertEquals(1, store.undelivered("ali").size());
            assertEquals(0, store.undelivered("judy").size());
        }
    }

    @Test
    public void groupMessagesSurviveRestartPerMember() throws Exception {
        File db = new File(folder.getRoot(), "chat.db");
        try (SqliteMessageStore store = new SqliteMessageStore(db.getPath())) {
            store.save(msg("g1", "sara", "Team", "hi"), List.of("ali", "judy"));
            store.markDelivered("g1", "ali");
        }
        try (SqliteMessageStore store = new SqliteMessageStore(db.getPath())) {
            assertEquals(0, store.undelivered("ali").size());
            assertEquals(1, store.undelivered("judy").size());
        }
    }
}