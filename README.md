# networks-project-chat-app
CSEN 503 networks project: local Wi-Fi chat app


## Storage and registration (extra feature 1)

**What it does**
- Users register with a username and password and log in again from any phone.
- Every message is saved in one SQLite file (`chat.db`). After login a user can ask for the full history and gets all messages they sent or received, on any device.
- Messages for a user who is offline are kept until that user acknowledges them, then sent in arrival order at the next login.
- Accounts and messages survive a server restart.

**How it works (main design decisions)**
- Passwords are never stored. Only a BCrypt hash is saved, and BCrypt puts a random salt inside every hash, so two users with the same password have different hashes. Unknown users and wrong passwords get the same error, and an unknown user still costs one BCrypt check, so timing does not reveal which names exist.
- Save first, then ack. The server stores the message, and only then does the protocol handler ack the sender. An acked message is therefore already on disk.
- Duplicates are stopped by the database: `messages.id` (the sender's UUID) is `UNIQUE` and the insert is `INSERT OR IGNORE`. This still works after a restart, unlike the in-memory dedup set, which is empty after a restart.
- Two tables: `messages` (one row per message, `seq` = server arrival order) and `deliveries` (one row per recipient and message). The second table lets a group message be acknowledged member by member. A message and its recipients are saved in one transaction.
- Order uses `seq`, not the phone's timestamp, because phone clocks differ.
- `markDelivered` matches on the recipient, so nobody can mark another user's message as delivered.
- Tests: 10 message-store tests and 8 user-store tests (duplicate id, delivery tracking, order, reopening the file, wrong password, duplicate username, salt).
- Restart check (tool in the repo, run on the real server): 10 messages saved and acked, server stopped and started again, then the offline user logs in. All 10 messages arrive once and in order, history shows them, and a resent message is acked but not delivered twice.

**Known limits**
- No rate limiting on login attempts.
- Passwords travel over plain `ws://` on the Wi-Fi (no TLS), so someone on the same network could read them.
- SQLite has a single writer. All writes go through one synchronized connection, which limits throughput (see Performance).
- Sender, recipient and time are stored in plain text. With end-to-end encryption on, the body is ciphertext, so a second device needs the same passphrase to read the history.
- History is sent in one piece (no paging) and there is no password reset.

## Performance evaluation (load test)

**Method (all three metrics)**
- `LoadRunner` starts N simulated phones in one program, so all of them share one clock. Phone i sends numbered messages to phone i+1 (a ring), so every phone sends and receives, and each phone acks what it receives like a real phone.
- Latency is measured at the sender: send to the server's ack (round trip). Delivery time (send to arrival at the receiver) is also valid here, because of the shared clock. It was within 1 ms of the ack time below saturation and within about 2% above it, so the tables show the ack time.
- Lost = sent but never delivered. Duplicates = delivered twice. **All runs: 0 lost, 0 duplicated, 0 errors.**
- Setup for every run: laptop running server and load test together (`host=localhost`), SQLite database, 100 ms between messages of one phone unless stated. Every run has 100 to 1000 samples. Values are milliseconds.

**Metric 1: scalability (JSON, 100-byte messages, 20 messages per phone)**

| Phones | Offered load (msg/s) | Delivered (msg/s) | Ack avg | Ack median | Ack p95 | Samples |
|---|---|---|---|---|---|---|
| 5 | 50 | 51 | 13.2 | 13 | 25 | 100 |
| 10 | 100 | 102 | 24.6 | 24 | 42 | 200 |
| 20 | 200 | 136 | 483.6 | 414 | 1106 | 400 |
| 50 | 500 | 141 | 2460.6 | 2642 | 4489 | 1000 |

- Up to 10 phones the server keeps up with the offered load and a message takes about 25 ms.
- From 20 phones the delivered rate stops at about 140 messages/s, and latency grows because messages queue (500 offered, 141 served at 50 phones). The ceiling is the same for both protocols (table below), so it is not the message format. Suspected cause: one disk commit per message in the synchronized SQLite store (not yet tested).
- Repeating the first three rows gave 14.3, 23.1 and 475.5 ms, so run-to-run noise is about 1 to 2 ms below saturation.
- The load test and the server share one laptop, so the 50-phone numbers also include CPU contention.

**Metric 2: protocol 1 (JSON) vs protocol 2 (PIPE)**

| Setup | Frame JSON | Frame PIPE | JSON ack avg / p95 | PIPE ack avg / p95 | Samples |
|---|---|---|---|---|---|
| 5 phones, 100 B | 217 B | 169 B | 14.3 / 24 | 13.4 / 22 | 100 |
| 10 phones, 100 B | 217 B | 169 B | 23.1 / 41 | 23.5 / 40 | 200 |
| 20 phones, 100 B (saturated) | 217 B | 169 B | 475.5 / 1110 | 639.6 / 1380 | 400 |
| 10 phones, 50 msgs, gap 50 ms (saturated) | 217 B | 169 B | 559.7 / 1050 | 533.2 / 1016 | 500 |

- PIPE frames are 48 bytes (22%) smaller than JSON for a 100-byte message, because JSON repeats the field names.
- Latency is the same within noise when the server is not saturated (differences of 1 ms or less).
- When saturated the order flips between runs (PIPE slower at 20 phones, faster at 10 phones with a 50 ms gap), so these runs show queueing, not a protocol difference. Both reach about 140 msg/s.

**Metric 3: message size (10 phones, gap 100 ms, 20 messages each, 200 samples per run)**

| Body size | Frame JSON | Frame PIPE | JSON overhead | JSON ack avg / p95 | PIPE ack avg / p95 |
|---|---|---|---|---|---|
| 50 B | 167 B | 119 B | +40% | 23.2 / 39 | 23.7 / 41 |
| 500 B | 617 B | 569 B | +8% | 23.1 / 41 | 22.8 / 43 |
| 2000 B | 2117 B | 2069 B | +2% | 22.8 / 39 | 23.4 / 41 |

- The JSON extra cost is a fixed 48 bytes, so it matters for short chat messages and almost disappears for long ones.
- Latency does not depend on size up to 2 KB, because the server is on the same machine and 2 KB is tiny for the CPU. Over real Wi-Fi the extra 48 bytes per message would cost slightly more, which these runs cannot show.

**Limits of these measurements**
- Server and clients run on one laptop (`localhost`), so there is no Wi-Fi delay and no near/far distance. The CSV has a `host` and `label` column so runs over the real hotspot can be added.
- Most configurations were run once. Only the 5, 10 and 20 phone JSON runs were repeated.
- Raw results: `chat-server/load-results.csv` (the rows labeled `laptop-localhost` are the ones used here).
